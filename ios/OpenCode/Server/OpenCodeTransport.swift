import Dependencies
import Foundation
import Synchronization

/// Session pools behind the live client. Tests can supply URLProtocol-backed
/// sessions without production flags or changing request/delegate behavior.
/// Read a pool where the task is made (`transport.request.data(…)`), never
/// keep one: `reset` swaps in fresh ones.
nonisolated struct OpenCodeTransport: Sendable {
  struct Pools: Sendable {
    var request: URLSession
    var measuredRequest: URLSession
    var media: URLSession
    var longPoll: URLSession
    var eventStream: URLSession
  }

  private let current: @Sendable () -> Pools
  /// Swaps every pool for a fresh one, so the next task opens a new
  /// connection instead of queueing behind sockets a sleep or a route
  /// change left wedged. Tasks already running finish on the old pool.
  let reset: @Sendable () -> Void

  var request: URLSession { current().request }
  var measuredRequest: URLSession { current().measuredRequest }
  var media: URLSession { current().media }
  var longPoll: URLSession { current().longPoll }
  var eventStream: URLSession { current().eventStream }

  /// Fixed pools that never reset.
  init(_ pools: Pools) {
    current = { pools }
    reset = {}
  }

  init(_ rotating: RotatingPools) {
    current = { rotating.current }
    reset = { rotating.reset() }
  }
}

/// The live pools: dedicated sessions (never `URLSession.shared`), swapped
/// on `reset`. A retired pool is invalidated a moment later with
/// `finishTasksAndInvalidate`, never `invalidateAndCancel`: a cancelled
/// POST reads as cancellation, which nothing retries or reconciles, so a
/// send or a form reply in flight must finish (or time out) on its own.
nonisolated final class RotatingPools: Sendable {
  /// Room for a burst of reads beside a few slow ones; the system default
  /// of six per host let six requests hung on a dead socket hold up the rest.
  static let connectionsPerHost = 12
  /// Long enough for a task made from a pool read just before the swap to
  /// be created on it before it's invalidated.
  static let retireDelay: Duration = .seconds(2)

  private let pools: Mutex<OpenCodeTransport.Pools>

  init() {
    pools = Mutex(Self.make())
  }

  var current: OpenCodeTransport.Pools { pools.withLock { $0 } }

  func reset() {
    let retired = pools.withLock { pools in
      defer { pools = Self.make() }
      return pools
    }
    Task.detached {
      try? await Task.sleep(for: Self.retireDelay)
      for session in [retired.request, retired.measuredRequest, retired.media, retired.longPoll, retired.eventStream] {
        session.finishTasksAndInvalidate()
      }
    }
  }

  private static func make() -> OpenCodeTransport.Pools {
    let request = uncached(.default)
    request.httpMaximumConnectionsPerHost = connectionsPerHost
    request.waitsForConnectivity = false
    let stream = uncached(.default)
    // Server heartbeats reset the idle interval, not a total stream deadline.
    stream.timeoutIntervalForRequest = 90
    let media = uncached(.ephemeral)
    media.timeoutIntervalForRequest = 20
    return OpenCodeTransport.Pools(
      request: URLSession(configuration: request),
      measuredRequest: URLSession(configuration: request),
      media: URLSession(configuration: media),
      longPoll: URLSession(configuration: uncached(.default)),
      eventStream: URLSession(configuration: stream)
    )
  }

  /// Every pool starts here: no `URLCache`, not even the `URLCache.shared`
  /// a default configuration inherits, so responses never land on disk.
  private static func uncached(_ configuration: URLSessionConfiguration) -> URLSessionConfiguration {
    configuration.urlCache = nil
    configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
    return configuration
  }
}

/// The HTTP caches earlier builds kept API responses in: the `http-cache`
/// directory and the files of the default `URLCache.shared`.
nonisolated enum LegacyResponseCache {
  /// What `URLCache` writes in `Caches/<bundle ID>`. The directory also
  /// holds Metal's and WebKit's caches, which stay.
  private static let sharedCacheItems = ["Cache.db", "Cache.db-shm", "Cache.db-wal", "fsCachedData"]

  /// Removes those caches from `caches`. Already gone is the usual case.
  static func remove(in caches: URL, bundleID: String?) {
    var items = [caches.appending(component: "http-cache", directoryHint: .isDirectory)]
    if let bundleID, !bundleID.isEmpty {
      let shared = caches.appending(component: bundleID, directoryHint: .isDirectory)
      items += sharedCacheItems.map { shared.appending(component: $0) }
    }
    for item in items {
      do {
        try FileManager.default.removeItem(at: item)
      } catch {
        guard (error as? CocoaError)?.code != .fileNoSuchFile else { continue }
        AppLog.network.error("Couldn’t remove the retired HTTP cache: \(OpenCodeClient.logDescription(error))")
      }
    }
  }
}

nonisolated extension OpenCodeTransport: DependencyKey {
  static let liveValue = Self(RotatingPools())

  static let testValue = Self(Pools(
    request: .shared,
    measuredRequest: .shared,
    media: .shared,
    longPoll: .shared,
    eventStream: .shared
  ))
}

nonisolated extension DependencyValues {
  var openCodeTransport: OpenCodeTransport {
    get { self[OpenCodeTransport.self] }
    set { self[OpenCodeTransport.self] = newValue }
  }
}
