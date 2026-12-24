@main
struct CompletedDrawableOrderValidation {
    static func main() {
        var order = MetallumCompletedDrawableOrder<String>()
        let first = order.enqueue(submit: 10, payload: "first")!
        let second = order.enqueue(submit: 11, payload: "second")!
        precondition(order.enqueue(submit: 10, payload: "duplicate") == nil)
        order.markCompleted(token: second, succeeded: true)
        precondition(order.takeReady() == nil)
        order.markCompleted(token: first, succeeded: false)
        order.markCompleted(token: first, succeeded: true)
        let failure = order.takeReady()!
        precondition(failure.payload == "first" && !failure.succeeded)
        let success = order.takeReady()!
        precondition(success.payload == "second" && success.succeeded)

        let stale = order.enqueue(submit: 13, payload: "old epoch")!
        order.reset()
        let current = order.enqueue(submit: 2, payload: "new epoch")!
        order.markCompleted(token: stale, succeeded: true)
        precondition(order.takeReady() == nil)
        order.markCompleted(token: current, succeeded: true)
        precondition(order.takeReady()?.payload == "new epoch")
        for submit in 3...6 {
            precondition(order.enqueue(submit: UInt64(submit), payload: "in flight") != nil)
        }
        precondition(order.enqueue(submit: 7, payload: "exceeds pool") == nil)
        print("Completed drawable FIFO ordering, failure, stale generation and pool bound passed.")
    }
}
