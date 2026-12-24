/** Orders successful CB completions by the original submit, even when callbacks arrive out of order. */
struct MetallumCompletedDrawableOrder<Payload> {
    struct Ready {
        let payload: Payload
        let succeeded: Bool
    }

    private struct Entry {
        let token: UInt64
        let payload: Payload
        var succeeded: Bool?
    }

    // CAMetalLayer can supply at most three drawables. Leave one slot for
    // a completion callback that has not yet removed its queue entry.
    private static var capacity: Int { 4 }
    private var entries: [Entry] = []
    private var lastSubmit: UInt64?
    private var nextToken: UInt64 = 0

    mutating func enqueue(submit: UInt64, payload: Payload) -> UInt64? {
        guard entries.count < Self.capacity, lastSubmit.map({ submit > $0 }) ?? true else { return nil }
        lastSubmit = submit
        nextToken &+= 1
        entries.append(Entry(token: nextToken, payload: payload))
        return nextToken
    }

    mutating func markCompleted(token: UInt64, succeeded: Bool) {
        guard let index = entries.firstIndex(where: { $0.token == token }),
              entries[index].succeeded == nil else { return }
        entries[index].succeeded = succeeded
    }

    mutating func takeReady() -> Ready? {
        guard let first = entries.first, let succeeded = first.succeeded else { return nil }
        entries.removeFirst()
        return Ready(payload: first.payload, succeeded: succeeded)
    }

    mutating func reset() {
        entries.removeAll(keepingCapacity: true)
        lastSubmit = nil
    }
}
