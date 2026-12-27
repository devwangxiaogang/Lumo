package main

import (
	"context"
	"encoding/binary"
	"log"
	"sync/atomic"
	"time"
)

const (
	astFrameBytes   = asrPCMBytesPerSecond * 80 / 1000
	astMaxDebtBytes = 8 * astFrameBytes // 640 ms, only against previously elapsed audio time
	astBurstBytes   = 2 * asrPCMBytesPerSecond
	astMaxPending   = astBurstBytes + astMaxDebtBytes
	astMaxPackets   = 48 // also bound tiny frames, including the finish event
	astMaxAge       = 1700 * time.Millisecond
	astCloseWait    = 5 * time.Second
)

// Audio is signed 16-bit, mono, 16 kHz. One byte is exactly 31,250 ns.
func astDuration(bytes int) time.Duration {
	return time.Duration(bytes) * (time.Second / asrPCMBytesPerSecond)
}

// The normal bucket is charged at read time. Only the queued AST path may
// carry a small negative balance after a gap. Never extend the initial burst,
// the session limit or the actual upstream write allowance.
func (v *liveInput) chargeAudio(now time.Time, size int) bool {
	if v.audioRate.take(now, size) {
		return true
	}
	if v.cap != "ast" || v.ast == nil || v.audioBytes == 0 ||
		v.audioRate.available-float64(size) < -astMaxDebtBytes ||
		astDuration(v.audioBytes+size-astBurstBytes) > now.Sub(v.ast.firstIn) {
		return false
	}
	v.audioRate.available -= float64(size)
	v.ast.deferred++
	return true
}

type astPacket struct {
	data       []byte
	index, pcm int
	arrived    time.Time
	finish     bool
}

// One client reader, one provider writer, one provider reader. Each section's
// counters have a single owner. Only pending crosses between the two queues.
// Log the final snapshot only after the workers have joined.
type astRelay struct {
	packets chan astPacket
	pending atomic.Int64
	// Session setup.
	started, startValidated, connected, opened time.Time
	stage, wire                                string
	// Client reader.
	firstIn, lastIn                          time.Time
	inFrames, inBytes, burst, deferred, peak int
	maxGap                                   time.Duration
	// Provider writer.
	firstOut, finishOut time.Time
	outFrames, outBytes int
	maxHold             time.Duration
	// Provider reader.
	ready, firstSource, firstTarget, firstPCM, ended time.Time
}

func newASTRelay(start time.Time) *astRelay {
	return &astRelay{packets: make(chan astPacket, astMaxPackets), started: start}
}

// Admission never waits for the writer. A blocked socket must not turn
// untrusted input into an unbounded queue in another goroutine.
func (a *astRelay) offer(p astPacket) bool {
	pending := a.pending.Add(int64(p.pcm))
	if pending > astMaxPending {
		a.pending.Add(-int64(p.pcm))
		return false
	}
	select {
	case a.packets <- p:
		if int(pending) > a.peak {
			a.peak = int(pending)
		}
		if p.pcm > 0 {
			if a.inFrames == 0 {
				a.firstIn = p.arrived
			} else {
				gap := p.arrived.Sub(a.lastIn)
				if gap > a.maxGap {
					a.maxGap = gap
				}
				if gap < 10*time.Millisecond {
					a.burst++
				}
			}
			a.inFrames++
			a.inBytes += p.pcm
			a.lastIn = p.arrived
		}
		return true
	default:
		a.pending.Add(-int64(p.pcm))
		return false
	}
}

// The time between two captures is the duration of the newer chunk. In
// particular, a short final chunk should not be delayed as if it were 80 ms.
// A regular 80 ms packet or the first packet after a gap needs no delay.
// Under load catch up at up to 2x, still subject to a second real token
// bucket at the provider boundary. Never schedule a control event on a timer.
func astDue(now, previous time.Time, pending int64, p astPacket) time.Time {
	if p.finish || previous.IsZero() {
		return now
	}
	spacing := astDuration(p.pcm) * 7 / 8
	if pending > 4*astFrameBytes || now.Sub(p.arrived) >= 200*time.Millisecond {
		spacing = astDuration(p.pcm) / 2
	}
	if due := previous.Add(spacing); due.After(now) {
		return due
	}
	return now
}

// Predict the sender's hard limit as well as the pacing delay. The copy of the
// bucket does not spend any credit. Only a real write attempt below charges it.
func astWriteAt(now, previous time.Time, pending int64, p astPacket, rate liveBucket) time.Time {
	due := astDue(now, previous, pending, p)
	if p.pcm == 0 || rate.take(due, p.pcm) {
		return due
	}
	return due.Add(astDuration(int(float64(p.pcm)-rate.available) + 1))
}

func astWait(ctx context.Context, until time.Time) bool {
	if ctx.Err() != nil {
		return false
	}
	d := time.Until(until)
	if d <= 0 {
		return true
	}
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-timer.C:
		return ctx.Err() == nil
	}
}

// Forward only validated event bytes. Do not pad, replay, merge or drop
// speech. On overload stop the session rather than skip words silently.
func (a *astRelay) run(ctx context.Context, write func(astPacket, time.Time) error) (string, int) {
	rate := newLiveBucket(a.started, asrPCMBytesPerSecond, astBurstBytes)
	var last time.Time
	for {
		var p astPacket
		select {
		case <-ctx.Done():
			return "", 0
		case next, ok := <-a.packets:
			if !ok {
				return "", 0
			}
			p = next
		}
		limit := p.arrived.Add(astMaxAge)
		if hard, ok := ctx.Deadline(); ok && hard.Before(limit) {
			limit = hard
		}
		due := astWriteAt(time.Now(), last, a.pending.Load(), p, rate)
		if !due.Before(limit) {
			return "ast_queue_age", p.index
		}
		if !astWait(ctx, due) {
			return "", 0
		}
		for p.pcm > 0 {
			now := time.Now()
			if rate.take(now, p.pcm) {
				break
			}
			// Round up to the next byte. Time spent waiting consumes the same
			// age and session budgets as a slow provider write.
			missing := int(float64(p.pcm)-rate.available) + 1
			wake := now.Add(astDuration(missing))
			if !wake.Before(limit) {
				return "ast_queue_age", p.index
			}
			if !astWait(ctx, wake) {
				return "", 0
			}
		}
		if ctx.Err() != nil {
			return "", 0
		}
		out := time.Now()
		if !out.Before(limit) {
			return "ast_queue_age", p.index
		}
		if err := write(p, limit); err != nil {
			if ctx.Err() != nil {
				return "", 0
			}
			return "provider_write", p.index
		}
		a.pending.Add(-int64(p.pcm))
		end := time.Now()
		if held := end.Sub(p.arrived); held > a.maxHold {
			a.maxHold = held
		}
		if p.finish {
			a.finishOut = end
			// 102 requests normal shutdown. Preserve the receive path for
			// pending subtitles, trailing TTS and the terminal 152/153.
			if astWait(ctx, end.Add(astCloseWait)) {
				return "provider_close_timeout", p.index
			}
			return "", 0
		}
		if a.outFrames == 0 {
			a.firstOut = end
		}
		a.outFrames++
		a.outBytes += p.pcm
		last = out
	}
}

// Called only after the sanitized event has been written downstream. Parse
// only its event tag; never retain a transcript, payload, URL or identifier.
func (a *astRelay) delivered(raw []byte, at time.Time) {
	if len(raw) < 2 || raw[0] != 2<<3 {
		return
	}
	event, n := binary.Uvarint(raw[1:])
	if n <= 0 {
		return
	}
	switch event {
	case 150:
		a.ready = at
	case 651, 652:
		if a.firstSource.IsZero() {
			a.firstSource = at
		}
	case 654, 655:
		if a.firstTarget.IsZero() {
			a.firstTarget = at
		}
	case 352:
		if a.firstPCM.IsZero() && len(raw) > 1+n+2 {
			a.firstPCM = at
		}
	case 152:
		a.ended = at
	}
}

func (a *astRelay) report() {
	ms := func(at time.Time) int64 {
		if at.IsZero() {
			return -1
		}
		return at.Sub(a.started).Milliseconds()
	}
	stage := a.stage
	if !a.ended.IsZero() {
		stage = "complete"
	}
	if stage == "" {
		stage = "cancelled"
	}
	wire := a.wire
	if wire == "" {
		wire = "pcm"
	}
	log.Printf("ast_timing stage=%s wire=%s elapsed_ms=%d start_ms=%d dial_ms=%d open_ms=%d ready_ms=%d first_in_ms=%d first_up_ms=%d source_ms=%d target_ms=%d audio_ms=%d finish_ms=%d end_ms=%d in=%d out=%d in_pcm_ms=%d out_pcm_ms=%d burst=%d deferred=%d peak_pcm_ms=%d max_gap_ms=%d max_hold_ms=%d",
		stage, wire, time.Since(a.started).Milliseconds(), ms(a.startValidated), ms(a.connected), ms(a.opened), ms(a.ready), ms(a.firstIn), ms(a.firstOut),
		ms(a.firstSource), ms(a.firstTarget), ms(a.firstPCM), ms(a.finishOut), ms(a.ended),
		a.inFrames, a.outFrames, astDuration(a.inBytes).Milliseconds(), astDuration(a.outBytes).Milliseconds(),
		a.burst, a.deferred, astDuration(a.peak).Milliseconds(), a.maxGap.Milliseconds(), a.maxHold.Milliseconds())
}
