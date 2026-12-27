package main

import (
	"bytes"
	"context"
	"errors"
	"reflect"
	"sync/atomic"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

func astTestPacket(n int, id byte) []byte {
	pcm := bytes.Repeat([]byte{id}, n)
	return astBytes(astNum(nil, 2, 200), 4, astBytes(nil, 14, pcm))
}

func astTestRelay(now time.Time) (*liveInput, *astRelay) {
	var ready atomic.Bool
	ready.Store(true)
	v := newLiveInput("ast", &ready, now)
	v.ast = newASTRelay(now)
	return v, v.ast
}

func offerTestPCM(t *testing.T, v *liveInput, now time.Time, n int) {
	t.Helper()
	raw := astTestPacket(n, byte(v.frames+1))
	normalized, err := v.next(websocket.BinaryMessage, raw, now)
	if err != nil || !bytes.Equal(normalized, raw) {
		t.Fatalf("input %d: %v", v.frames, err)
	}
	if !v.ast.offer(astPacket{data: normalized, pcm: n, index: v.frames, arrived: now}) {
		t.Fatal("queue refused admissible packet")
	}
}

func TestASTRegularFramesAndShortTailDoNotWait(t *testing.T) {
	base := time.Unix(20, 0)
	var last time.Time
	now := base
	for i := 0; i < 3750; i++ {
		now = now.Add(80 * time.Millisecond)
		p := astPacket{arrived: now, pcm: astFrameBytes}
		if due := astDue(now, last, astFrameBytes, p); !due.Equal(now) {
			t.Fatalf("regular frame %d moved by %v", i, due.Sub(now))
		}
		last = now
	}
	for _, n := range []int{2, 6400, 640, 2560, 3200, 1600, 512, 2} {
		now = now.Add(astDuration(n))
		if due := astDue(now, last, int64(n), astPacket{arrived: now, pcm: n}); !due.Equal(now) {
			t.Fatalf("short tail moved: %d", n)
		}
		last = now
	}
	after := now.Add(8 * time.Second)
	if !astDue(after, now, 12*astFrameBytes, astPacket{arrived: after, pcm: astFrameBytes}).Equal(after) {
		t.Fatal("first packet after gap delayed")
	}
	if !astDue(after, after, 0, astPacket{arrived: after, finish: true}).Equal(after) {
		t.Fatal("finish received its own delay")
	}
}

// Reproduce 64 frames in 8.331s, with the final 26 delivered by a single TCP burst.
// Model the clock explicitly so this test does not sleep for eight seconds.
func TestASTFrame64AfterJitterIsPacedAndRepaid(t *testing.T) {
	start := time.Unix(100, 0)
	v, q := astTestRelay(start)
	upstream := newLiveBucket(start, asrPCMBytesPerSecond, astBurstBytes)
	var last time.Time
	sent := 0
	drain := func(tick time.Time) {
		p := <-q.packets
		sent++
		if p.index != sent || !bytes.Equal(p.data, astTestPacket(astFrameBytes, byte(sent))) {
			t.Fatalf("order or content changed at %d", sent)
		}
		due := astWriteAt(tick, last, q.pending.Load(), p, upstream)
		if due.Before(p.arrived) || due.Sub(p.arrived) >= astMaxAge || !upstream.take(due, p.pcm) {
			t.Fatalf("budget failure at %d", sent)
		}
		if sent > 39 && due.Sub(last) < 40*time.Millisecond {
			t.Fatalf("burst not spaced at %d", sent)
		}
		last = due
		q.pending.Add(-int64(p.pcm))
	}
	for i := 0; i < 38; i++ {
		at := start.Add(time.Duration(i+1) * 80 * time.Millisecond)
		offerTestPCM(t, v, at, astFrameBytes)
		drain(at)
	}
	at := start.Add(8331 * time.Millisecond)
	for i := 0; i < 26; i++ {
		offerTestPCM(t, v, at, astFrameBytes)
	}
	if v.frames != 64 || q.deferred != 1 || v.audioBytes != 64*astFrameBytes || q.pending.Load() != 26*astFrameBytes {
		t.Fatalf("frames=%d deferred=%d bytes=%d pending=%d", v.frames, q.deferred, v.audioBytes, q.pending.Load())
	}
	drain(at)
	if !last.Equal(at) {
		t.Fatal("first frame in catch-up burst delayed")
	}
	for len(q.packets) > 0 {
		drain(last)
	}
	if held := last.Sub(at); held < time.Second || held >= astMaxAge {
		t.Fatalf("unexpected hold: %v", held)
	}
	// A real 80 ms stream continues. No new burst budget appears simply because
	// the provider is catching up.
	for i := 1; i <= 50; i++ {
		next := at.Add(time.Duration(i) * 80 * time.Millisecond)
		offerTestPCM(t, v, next, astFrameBytes)
		if next.Before(last) {
			drain(last)
		} else {
			drain(next)
		}
		// 26 x 80 ms exceeds the 2-second burst by one frame. The hard sender
		// budget requires this debt to remain until a real pause in the input.
		if i == 50 {
			lag := last.Sub(next)
			if lag < 80*time.Millisecond || lag > 80*time.Millisecond+astDuration(1) {
				t.Fatal("expected exactly one frame of outstanding debt", lag)
			}
		}
	}
	if q.deferred == 0 || v.audioRate.available > 1 {
		t.Fatal("debt was forgiven instead of charged")
	}
	afterGap := at.Add(52 * 80 * time.Millisecond)
	offerTestPCM(t, v, afterGap, astFrameBytes)
	drain(afterGap)
	if last.Sub(afterGap) > astDuration(1) {
		t.Fatal("catch-up did not finish at the first natural pause", last.Sub(afterGap))
	}
}

func TestASTNoStartupBurstOrContinuedDebtExemption(t *testing.T) {
	now := time.Unix(33, 0)
	v, _ := astTestRelay(now)
	for i := 0; i < 25; i++ {
		offerTestPCM(t, v, now, astFrameBytes)
	}
	if _, err := v.next(websocket.BinaryMessage, astTestPacket(astFrameBytes, 1), now); !errors.Is(err, errAudioAllowance) {
		t.Fatal("startup allowance widened")
	}
	v, q := astTestRelay(now)
	offerTestPCM(t, v, now, astFrameBytes)
	first := <-q.packets
	q.pending.Add(-int64(first.pcm))
	later := now.Add(20 * time.Second)
	for i := 0; i < 33; i++ {
		offerTestPCM(t, v, later, astFrameBytes)
	}
	if _, err := v.next(websocket.BinaryMessage, astTestPacket(astFrameBytes, 1), later); !errors.Is(err, errAudioAllowance) {
		t.Fatal("oversize burst accepted")
	}
	if _, err := v.next(websocket.BinaryMessage, astTestPacket(astFrameBytes, 1), later.Add(40*time.Millisecond)); !errors.Is(err, errAudioAllowance) {
		t.Fatal("debt not enforced")
	}
	if _, err := v.next(websocket.BinaryMessage, astTestPacket(astFrameBytes, 1), later.Add(80*time.Millisecond)); err != nil {
		t.Fatal("repaid frame rejected")
	}
	before := v.audioBytes
	if _, err := v.next(websocket.BinaryMessage, astTestPacket(1, 1), later); err == nil || v.audioBytes != before {
		t.Fatal("odd PCM accepted")
	}
	v.audioBytes = liveMaxSeconds * asrPCMBytesPerSecond
	if _, err := v.next(websocket.BinaryMessage, astTestPacket(2, 1), later); !errors.Is(err, errASTDuration) {
		t.Fatal("session limit lifted")
	}
}

func TestASTQueueBoundsBothBytesAndFrames(t *testing.T) {
	start := time.Now()
	q := newASTRelay(start)
	for i := 0; i < astMaxPackets; i++ {
		if !q.offer(astPacket{arrived: start, pcm: 2}) {
			t.Fatal("early count rejection")
		}
	}
	if q.offer(astPacket{arrived: start, pcm: 2}) || q.pending.Load() != 2*astMaxPackets {
		t.Fatal("queue count or accounting broken")
	}
	q = newASTRelay(start)
	for i := 0; i < astMaxPending/astFrameBytes; i++ {
		if !q.offer(astPacket{arrived: start, pcm: astFrameBytes}) {
			t.Fatal("early size rejection")
		}
	}
	if q.offer(astPacket{arrived: start, pcm: 2}) || q.pending.Load() != astMaxPending {
		t.Fatal("queue byte cap broken")
	}
}

func TestASTRelayFinishDrainsInOrderAndWaitsForProvider(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	start := time.Now()
	v, q := astTestRelay(start)
	for _, n := range []int{640, 2560, 320} {
		offerTestPCM(t, v, start, n)
	}
	finish := astNum(nil, 2, 102)
	data, err := v.next(websocket.BinaryMessage, finish, start)
	if err != nil || !v.finished || !q.offer(astPacket{data: data, index: 4, arrived: start, finish: true}) {
		t.Fatal("no finish")
	}
	if _, err = v.next(websocket.BinaryMessage, astTestPacket(320, 5), start); err == nil {
		t.Fatal("accepted packet after finish")
	}
	written := make(chan struct{})
	done := make(chan string, 1)
	var got []int
	go func() {
		stage, _ := q.run(ctx, func(p astPacket, deadline time.Time) error {
			got = append(got, p.index)
			if deadline.After(p.arrived.Add(astMaxAge)) {
				return errors.New("write deadline extended")
			}
			if p.finish {
				close(written)
			}
			return nil
		})
		done <- stage
	}()
	select {
	case <-written:
	case <-time.After(2 * time.Second):
		t.Fatal("finish did not drain")
	}
	select {
	case <-done:
		t.Fatal("closed before final provider event")
	default:
	}
	cancel()
	if stage := <-done; stage != "" || !reflect.DeepEqual(got, []int{1, 2, 3, 4}) || q.pending.Load() != 0 || q.outFrames != 3 || q.outBytes != 3520 {
		t.Fatalf("stage=%q writes=%v frames=%d bytes=%d", stage, got, q.outFrames, q.outBytes)
	}
}

func TestASTRelayFailsClosedOnExpiryFailureOrCancellation(t *testing.T) {
	noSend := func(astPacket, time.Time) error { t.Fatal("sent forbidden data"); return nil }
	now := time.Now()
	expired := newASTRelay(now)
	expired.offer(astPacket{index: 1, arrived: now.Add(-astMaxAge), pcm: 640})
	if stage, id := expired.run(context.Background(), noSend); stage != "ast_queue_age" || id != 1 {
		t.Fatal(stage, id)
	}
	broken := newASTRelay(now)
	broken.offer(astPacket{index: 1, arrived: now, pcm: 640})
	broken.offer(astPacket{index: 2, arrived: now, pcm: 640})
	count := 0
	stage, id := broken.run(context.Background(), func(astPacket, time.Time) error { count++; return errors.New("device or provider private text") })
	if stage != "provider_write" || count != 1 || id != 1 {
		t.Fatal("failed write retried or private detail included")
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if stage, _ := broken.run(ctx, noSend); stage != "" {
		t.Fatal(stage)
	}
	ctx, cancel = context.WithCancel(context.Background())
	stop := make(chan bool, 1)
	go func() { stop <- astWait(ctx, time.Now().Add(time.Minute)) }()
	cancel()
	select {
	case sent := <-stop:
		if sent {
			t.Fatal("cancel ignored")
		}
	case <-time.After(time.Second):
		t.Fatal("timer did not stop")
	}
}

func TestASTTimingUsesOnlyFirstSanitizedContentEvents(t *testing.T) {
	start := time.Unix(88, 0)
	a := newASTRelay(start)
	for i, raw := range [][]byte{
		astNum(nil, 2, 150), astNum(nil, 2, 651), astStr(astNum(nil, 2, 651), 4, "first"),
		astStr(astNum(nil, 2, 652), 4, "last"), astStr(astNum(nil, 2, 654), 4, "target"),
		astBytes(astNum(nil, 2, 352), 3, nil), astBytes(astNum(nil, 2, 352), 3, []byte{0, 1}), astNum(nil, 2, 152),
	} {
		data, _, _, _, _, _, err := sanitizeASTResponse(raw)
		if err != nil {
			t.Fatal(err)
		}
		a.delivered(data, start.Add(time.Duration(i)*time.Second))
	}
	if a.ready != start || a.firstSource.Sub(start) != 2*time.Second || a.firstTarget.Sub(start) != 4*time.Second ||
		a.firstPCM.Sub(start) != 6*time.Second || a.ended.Sub(start) != 7*time.Second {
		t.Fatal("incorrect AST milestone")
	}
}
