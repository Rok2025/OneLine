import Darwin
import Foundation

struct Endpoint: Equatable {
    let host: String
    let port: Int

    var url: URL {
        // Endpoints are constructed from numeric IPv4 interface addresses.
        URL(string: "http://\(host):\(port)")!
    }

    static func localHost() -> String {
        var interfaces: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&interfaces) == 0, let first = interfaces else { return "127.0.0.1" }
        defer { freeifaddrs(first) }

        var addresses: [(name: String, ip: String)] = []
        var current: UnsafeMutablePointer<ifaddrs>? = first
        while let entry = current {
            let info = entry.pointee
            current = info.ifa_next
            let name = String(cString: info.ifa_name)
            guard name.hasPrefix("en"),
                  info.ifa_flags & UInt32(IFF_UP | IFF_RUNNING) == UInt32(IFF_UP | IFF_RUNNING),
                  let address = info.ifa_addr, address.pointee.sa_family == UInt8(AF_INET)
            else { continue }

            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(address, socklen_t(address.pointee.sa_len), &host, socklen_t(host.count),
                              nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let ip = String(cString: host)
            let parts = ip.split(separator: ".").compactMap { Int($0) }
            guard parts.count == 4 else { continue }
            let privateAddress = parts[0] == 10 || (parts[0] == 172 && (16...31).contains(parts[1]))
                || (parts[0] == 192 && parts[1] == 168)
            if privateAddress { addresses.append((name, ip)) }
        }
        return addresses.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }.first?.ip
            ?? "127.0.0.1"
    }
}

enum ProbeResult {
    case ready(processing: Bool)
    case otherService
    case unavailable
}

private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

struct BackendMonitor {
    private let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 1.0
        config.timeoutIntervalForResource = 1.5
        config.connectionProxyDictionary = [:]
        return URLSession(configuration: config, delegate: NoRedirects(), delegateQueue: nil)
    }()

    func probe(_ endpoint: Endpoint) async -> ProbeResult {
        let request = URLRequest(url: endpoint.url.appendingPathComponent("healthz"),
                                 cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 1)
        guard let (_, response) = try? await session.data(for: request),
              let http = response as? HTTPURLResponse else { return .unavailable }
        guard http.statusCode == 200, http.url == request.url,
              http.value(forHTTPHeaderField: "X-OneLine-Server") == "OneLineServer"
        else { return .otherService }
        return .ready(processing: http.value(forHTTPHeaderField: "X-OneLine-State") == "processing")
    }
}

@MainActor
final class BackendRunner {
    let logFile: URL
    private let workerDirectory: URL
    private var process: Process?
    private var output: FileHandle?
    private(set) var endpoint: Endpoint?
    private(set) var startedAt: Date?
    var onExit: ((Int32) -> Void)?

    init(workerDirectory: URL, logFile: URL) {
        self.workerDirectory = workerDirectory
        self.logFile = logFile
    }

    var ownsProcess: Bool { process != nil }

    func prepareLog() throws {
        let fs = FileManager.default
        try fs.createDirectory(at: logFile.deletingLastPathComponent(), withIntermediateDirectories: true,
                               attributes: [.posixPermissions: 0o700])
        if !fs.fileExists(atPath: logFile.path),
           !fs.createFile(atPath: logFile.path, contents: nil, attributes: [.posixPermissions: 0o600]) {
            throw CocoaError(.fileWriteUnknown)
        }
    }

    func start(at endpoint: Endpoint) throws {
        guard process == nil else { return }
        let python = workerDirectory.appendingPathComponent(".venv/bin/python")
        guard FileManager.default.isExecutableFile(atPath: python.path) else {
            throw NSError(domain: "OneLineServer", code: 1, userInfo: [
                NSLocalizedDescriptionKey: "找不到 OneLineServer 的 Python 环境。请在 server/worker 运行 uv sync --locked。",
            ])
        }
        try prepareLog()
        let file = try FileHandle(forWritingTo: logFile)
        do {
            try file.seekToEnd()
            let task = Process()
            task.currentDirectoryURL = workerDirectory
            task.executableURL = python
            task.arguments = ["-u", "-m", "uvicorn", "oneline.app:app", "--host", endpoint.host,
                              "--port", String(endpoint.port), "--no-access-log",
                              "--timeout-graceful-shutdown", "10"]
            var environment = ProcessInfo.processInfo.environment
            environment["PATH"] = "/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
                + (environment["PATH"].map { ":" + $0 } ?? "")
            task.environment = environment
            task.standardOutput = file
            task.standardError = file
            task.terminationHandler = { [weak self] child in
                let status = child.terminationStatus
                Task { @MainActor in self?.finished(status: status) }
            }
            try task.run()
            process = task
            output = file
            self.endpoint = endpoint
            startedAt = Date()
        } catch {
            try? file.close()
            throw error
        }
    }

    func stop() {
        if let child = process, child.isRunning { child.terminate() }
    }

    private func finished(status: Int32) {
        try? output?.close()
        output = nil
        process = nil
        endpoint = nil
        startedAt = nil
        onExit?(status)
    }
}
