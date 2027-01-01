package org.openfyt.companion;

/** One command on one connection. A Binder handoff only confirms local submission. */
final class WriteReceipt {
    enum State { REJECTED, QUEUED, USB_TRANSFERRED, BINDER_SUBMITTED, FAILED, INVALIDATED, ACKNOWLEDGED, TIMED_OUT }
    private final int epoch;
    private final long deadline;
    private State state = State.QUEUED;

    WriteReceipt(int epoch, long now) {
        this.epoch = epoch;
        deadline = now + 5000;
    }

    synchronized void complete(State result) {
        if (state == State.QUEUED) state = result;
    }

    synchronized State status(int current, long now) {
        if (state == State.QUEUED || state == State.USB_TRANSFERRED || state == State.BINDER_SUBMITTED) {
            if (current != epoch) state = State.INVALIDATED;
            else if (now >= deadline) state = State.TIMED_OUT;
        }
        return state;
    }

    synchronized boolean acknowledge(int current, long now) {
        State value = status(current, now);
        if (value != State.USB_TRANSFERRED && value != State.BINDER_SUBMITTED) return false;
        state = State.ACKNOWLEDGED;
        return true;
    }
}
