package main

import (
	"context"
	"reflect"
	"testing"
	"time"
)

func TestCadenceFirstFrameImmediateRegularFramesUnchanged(t *testing.T) {
	var clock realtimeCadence
	start := time.Now()
	for i := 0; i < 15000; i++ {
		at := start.Add(time.Duration(i) * realtimeFrame)
		if due := clock.schedule(at, 640); !due.Equal(at) {
			t.Fatalf("regular packet %d moved by %v", i, due.Sub(at))
		}
	}
	other := start.Add(301 * time.Second)
	if !clock.schedule(other, 3200).Equal(other) || !clock.schedule(other, 640).Equal(other) {
		t.Fatal("nonstandard frame or first frame delayed")
	}
}

func TestCadenceSpreadsBurstsWithoutMovingCommitOrAccumulatingLag(t *testing.T) {
	start := time.Now()
	var clock realtimeCadence
	for i, want := range []time.Duration{0, 20, 40, 60, 64, 64} {
		got := clock.schedule(start, 640).Sub(start)
		if got != want*time.Millisecond {
			t.Fatalf("packet %d due after %v", i, got)
		}
	}
	if !clock.schedule(start, 0).Equal(start) {
		t.Fatal("control assigned a delay")
	}
	if !clock.schedule(start, 640).Equal(start) {
		t.Fatal("clock leaked into next press")
	}
	late := start.Add(5 * time.Second)
	if !clock.schedule(late, 640).Equal(late) {
		t.Fatal("late frame was held")
	}
	for i := 2; i < 350; i++ {
		arrival := late
		if i > 250 {
			arrival = late.Add(time.Duration(i-250) * realtimeFrame)
		}
		due := clock.schedule(arrival, 640)
		if due.Before(arrival) || due.After(arrival.Add(realtimeMaxHold)) {
			t.Fatalf("unbounded delay %v", due.Sub(arrival))
		}
		if i > 265 && !due.Equal(arrival) {
			t.Fatal("gap extended the conversation clock")
		}
	}
}

func TestCadencePreservesFIFOAndStopsOnHangup(t *testing.T) {
	queue := make(chan realtimeFrameWrite, 5)
	now := time.Now()
	for i := 1; i <= 5; i++ {
		queue <- realtimeFrameWrite{index: i, arrived: now, due: now.Add(time.Duration(i) * time.Millisecond), last: i == 4}
	}
	var sent []int
	relayRealtimeFrames(context.Background(), queue, func(p realtimeFrameWrite) bool { sent = append(sent, p.index); return true })
	if !reflect.DeepEqual(sent, []int{1, 2, 3, 4}) {
		t.Fatal("frame reordered, replayed or sent after close", sent)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	relayRealtimeFrames(ctx, queue, func(realtimeFrameWrite) bool { t.Fatal("cancelled packet forwarded"); return true })
	delayed := make(chan realtimeFrameWrite, 1)
	delayed <- realtimeFrameWrite{due: time.Now().Add(time.Minute)}
	ctx, cancel = context.WithCancel(context.Background())
	finished := make(chan struct{})
	go func() {
		defer close(finished)
		relayRealtimeFrames(ctx, delayed, func(realtimeFrameWrite) bool { t.Error("queued audio outlived context"); return false })
	}()
	time.Sleep(10 * time.Millisecond)
	cancel()
	select {
	case <-finished:
	case <-time.After(time.Second):
		t.Fatal("abort blocked by pacer")
	}
}

func TestCadenceStillPacesAfterIsolatedLateFrame(t *testing.T) {
	start := time.Now()
	var c realtimeCadence
	c.schedule(start, 640)
	late := start.Add(4500 * time.Millisecond)
	if !c.schedule(late, 640).Equal(late) {
		t.Fatal("first late frame should not wait")
	}
	for idx := 1; idx <= 3; idx++ {
		got := c.schedule(late.Add(time.Duration(idx)*time.Millisecond), 640)
		if !got.Equal(late.Add(time.Duration(idx) * realtimeFrame)) {
			t.Fatalf("stall disabled spacing: %d %v", idx, got.Sub(late))
		}
	}
	control := late.Add(4 * time.Millisecond)
	if !c.schedule(control, 0).Equal(control) {
		t.Fatal("control requested extra delay")
	}
}
