package main

import (
	"context"
	"log"
	"time"
)

const (
	realtimeFrame    = 20 * time.Millisecond
	realtimePCMBytes = asrPCMBytesPerSecond / 50
	realtimeMaxHold  = 64 * time.Millisecond
)

// The mobile link can deliver several adjacent frames in one TCP read.
// Never postpone the first frame, extend the session clock after a long stall,
// or deliberately hold any packet more than 64 ms. Non-audio messages retain
// FIFO ordering without their own delay. No audio is generated or replayed.
type realtimeCadence struct {
	lastArrival, lastDue time.Time
}

func (c *realtimeCadence) schedule(arrival time.Time, audioBytes int) time.Time {
	if audioBytes != realtimePCMBytes {
		*c = realtimeCadence{}
		return arrival
	}
	// Compare adjacent arrivals instead of carrying a nominal clock from
	// the start of the utterance. A one-off multi-second network stall must
	// not disable smoothing for all of the packets that follow it.
	due := arrival
	if !c.lastArrival.IsZero() {
		spacing := realtimeFrame
		if arrival.Sub(c.lastArrival) >= 8*time.Millisecond {
			// A new batch can catch up by at most 4 ms per frame.
			spacing -= 4 * time.Millisecond
		}
		if earliest := c.lastDue.Add(spacing); earliest.After(due) {
			due = earliest
		}
		if bound := arrival.Add(realtimeMaxHold); due.After(bound) {
			due = bound
		}
	}
	c.lastArrival, c.lastDue = arrival, due
	return due
}

type realtimeFrameWrite struct {
	data           []byte
	index          int
	arrived, due   time.Time
	standard, last bool
}

// One bounded queue per realtime socket. Validation and quota accounting
// stay in the original reader, using arrival times before any smoothing.
func relayRealtimeFrames(ctx context.Context, queue <-chan realtimeFrameWrite, send func(realtimeFrameWrite) bool) {
	var previousIn, previousOut time.Time
	var frames, inBurst, outBurst, lateIn, lateOut int
	var maxHold time.Duration
	defer func() {
		if frames >= 50 {
			log.Printf("realtime_cadence frames=%d in_fast=%d out_fast=%d in_gap=%d out_gap=%d max_hold_ms=%d", frames, inBurst, outBurst, lateIn, lateOut, maxHold.Milliseconds())
		}
	}()
	for {
		var packet realtimeFrameWrite
		select {
		case <-ctx.Done():
			return
		case f, ok := <-queue:
			if !ok {
				return
			}
			packet = f
		}
		if wait := time.Until(packet.due); wait > 0 {
			timer := time.NewTimer(wait)
			select {
			case <-ctx.Done():
				timer.Stop()
				return
			case <-timer.C:
			}
		}
		if ctx.Err() != nil {
			return
		}
		out := time.Now()
		if packet.standard {
			if !previousIn.IsZero() {
				if packet.arrived.Sub(previousIn) < 8*time.Millisecond {
					inBurst++
				}
				if out.Sub(previousOut) < 8*time.Millisecond {
					outBurst++
				}
				if packet.arrived.Sub(previousIn) > 40*time.Millisecond {
					lateIn++
				}
				if out.Sub(previousOut) > 40*time.Millisecond {
					lateOut++
				}
			}
			if held := packet.due.Sub(packet.arrived); held > maxHold {
				maxHold = held
			}
			previousIn, previousOut = packet.arrived, out
			frames++
		} else {
			previousIn, previousOut = time.Time{}, time.Time{}
		}
		if !send(packet) || packet.last {
			return
		}
	}
}
