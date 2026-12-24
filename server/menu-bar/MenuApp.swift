import AppKit
import Foundation

private enum ServiceState: Equatable {
    case checking, stopped, starting, stopping, unavailable, failed, occupied
    case responding(processing: Bool, managed: Bool)

    var label: String {
        switch self {
        case .checking: return "正在检查"
        case .stopped: return "未启动"
        case .starting: return "正在启动"
        case .stopping: return "正在停止"
        case .unavailable: return "运行中 · 服务无响应"
        case .failed: return "后端已退出 · 查看运行日志"
        case .occupied: return "8788 端口已被其他服务使用"
        case let .responding(processing, managed):
            let activity = processing ? "正在处理录音" : "在线待命"
            return managed ? activity : "\(activity) · 由外部启动"
        }
    }

    var isResponding: Bool {
        if case .responding = self { return true }
        return false
    }
}

@MainActor
private final class MenuController: NSObject, NSApplicationDelegate, NSMenuDelegate {
    private let runner: BackendRunner
    private let monitor = BackendMonitor()
    private let port = 8788
    private lazy var outlineIcon = makeIcon("quote.bubble")
    private lazy var filledIcon = makeIcon("quote.bubble.fill") ?? outlineIcon
    private var item: NSStatusItem!
    private let statusItem = NSMenuItem()
    private let addressItem = NSMenuItem()
    private var startItem: NSMenuItem!
    private var stopItem: NSMenuItem!
    private var quitItem: NSMenuItem!
    private var timer: Timer?
    private var state: ServiceState = .checking
    private var advertised = Endpoint(host: "127.0.0.1", port: 8788)
    private var observed: Endpoint?
    private var lastExitWasUnexpected = false
    private var stopRequested = false
    private var waitingToQuit = false
    private var checking = false
    private var revision = 0

    init(workerDirectory: URL, logFile: URL) {
        runner = BackendRunner(workerDirectory: workerDirectory, logFile: logFile)
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
        item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        item.button?.imagePosition = .imageLeft
        item.button?.image = outlineIcon ?? filledIcon
        item.button?.title = item.button?.image == nil ? "OneLine" : " OneLine"
        let menu = NSMenu()
        menu.autoenablesItems = false
        menu.delegate = self
        let name = NSMenuItem(title: "OneLineServer", action: nil, keyEquivalent: "")
        name.isEnabled = false
        for entry in [name, statusItem, addressItem] {
            entry.isEnabled = false
            menu.addItem(entry)
        }
        menu.addItem(.separator())
        startItem = add("启动后端", #selector(startServer), to: menu)
        stopItem = add("停止后端", #selector(stopServer), to: menu)
        menu.addItem(.separator())
        _ = add("复制连接地址", #selector(copyAddress), to: menu)
        _ = add("查看语音记录…", #selector(openHistory), to: menu)
        _ = add("打开运行日志…", #selector(openLog), to: menu)
        menu.addItem(.separator())
        quitItem = add("退出菜单栏工具", #selector(quit), to: menu)
        item.menu = menu
        runner.onExit = { [weak self] status in self?.serverExited(status) }
        advertised = preferredEndpoint()
        render()
        refresh()
        let poll = Timer(timeInterval: 3, target: self, selector: #selector(refresh), userInfo: nil, repeats: true)
        timer = poll
        RunLoop.main.add(poll, forMode: .common)
        NSLog("OneLineServer menu bar item created (visible: %@)", item.isVisible ? "yes" : "no")
    }

    func menuWillOpen(_ menu: NSMenu) { refresh() }

    private func makeIcon(_ symbol: String) -> NSImage? {
        let image = NSImage(systemSymbolName: symbol, accessibilityDescription: "OneLineServer")?
            .withSymbolConfiguration(.init(pointSize: 16, weight: .medium))
        image?.isTemplate = true
        return image
    }

    private func add(_ label: String, _ selector: Selector, to menu: NSMenu) -> NSMenuItem {
        let row = NSMenuItem(title: label, action: selector, keyEquivalent: "")
        row.target = self
        menu.addItem(row)
        return row
    }

    private func preferredEndpoint() -> Endpoint {
        Endpoint(host: Endpoint.localHost(), port: port)
    }

    @objc private func refresh() {
        guard !checking else { return }
        checking = true
        let currentRevision = revision
        let ownedAddress = runner.endpoint
        let preferred = ownedAddress ?? preferredEndpoint()
        let loopback = Endpoint(host: "127.0.0.1", port: port)
        let candidates = ownedAddress != nil || preferred == loopback ? [preferred] : [preferred, loopback]

        Task { [weak self] in
            guard let self else { return }
            defer { checking = false }
            var result: (endpoint: Endpoint, processing: Bool)?
            var otherListener = false
            for address in candidates {
                switch await monitor.probe(address) {
                case let .ready(processing):
                    result = (address, processing)
                case .otherService:
                    otherListener = true
                case .unavailable:
                    break
                }
                if result != nil { break }
            }
            guard revision == currentRevision else { return }
            observed = result?.endpoint
            advertised = observed ?? preferred
            if stopRequested {
                state = .stopping
            } else if let result {
                state = .responding(processing: result.processing, managed: runner.ownsProcess)
                lastExitWasUnexpected = false
            } else if let startedAt = runner.startedAt {
                state = Date().timeIntervalSince(startedAt) < 6 ? .starting : .unavailable
            } else if otherListener {
                state = .occupied
            } else {
                state = lastExitWasUnexpected ? .failed : .stopped
            }
            render()
        }
    }

    private func render() {
        statusItem.title = "状态：\(state.label)"
        let location = advertised.host == "127.0.0.1" ? "本机" : "局域网"
        addressItem.title = "\(location)：\(advertised.host):\(advertised.port)"
        let image = state.isResponding ? filledIcon : (outlineIcon ?? filledIcon)
        if let image, item.button?.image !== image { item.button?.image = image }
        item.button?.toolTip = "OneLineServer · \(state.label)"
        item.button?.setAccessibilityLabel("OneLineServer，\(state.label)")
        startItem.isEnabled = state == .stopped || state == .failed
        let processing = state == .responding(processing: true, managed: true)
        stopItem.isEnabled = runner.ownsProcess && !stopRequested && !processing
        quitItem.title = runner.ownsProcess ? "停止后端并退出" : "退出菜单栏工具"
        quitItem.isEnabled = !waitingToQuit
    }

    @objc private func startServer() {
        guard startItem.isEnabled, !runner.ownsProcess, observed == nil else { return }
        let endpoint = preferredEndpoint()
        do {
            try runner.start(at: endpoint)
            revision += 1
            advertised = endpoint
            state = .starting
            lastExitWasUnexpected = false
            render()
            refresh()
        } catch {
            alert("启动 OneLineServer 失败", detail: error.localizedDescription)
        }
    }

    @objc private func stopServer() {
        guard runner.ownsProcess, !stopRequested else { return }
        revision += 1
        stopRequested = true
        state = .stopping
        render()
        runner.stop()
    }

    private func serverExited(_ status: Int32) {
        revision += 1
        lastExitWasUnexpected = !stopRequested
        stopRequested = false
        observed = nil
        state = lastExitWasUnexpected ? .failed : .stopped
        NSLog("OneLineServer exited with status %d", status)
        render()
        if waitingToQuit {
            NSApp.reply(toApplicationShouldTerminate: true)
        } else {
            refresh()
        }
    }

    @objc private func copyAddress() {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(advertised.url.absoluteString, forType: .string)
    }

    @objc private func openHistory() {
        guard let address = URL(string: "http://127.0.0.1:8790/history?source=oneline") else { return }
        if !NSWorkspace.shared.open(address) {
            alert("无法打开语音记录", detail: address.absoluteString)
        }
    }

    @objc private func openLog() {
        do {
            try runner.prepareLog()
            if !NSWorkspace.shared.open(runner.logFile) {
                alert("无法打开日志", detail: runner.logFile.path)
            }
        } catch {
            alert("无法打开日志", detail: error.localizedDescription)
        }
    }

    private func alert(_ message: String, detail: String) {
        NSApp.activate(ignoringOtherApps: true)
        let notice = NSAlert()
        notice.messageText = message
        notice.informativeText = detail
        notice.runModal()
    }

    @objc private func quit() { NSApp.terminate(nil) }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        guard runner.ownsProcess else { return .terminateNow }
        waitingToQuit = true
        stopServer()
        return .terminateLater
    }

    func applicationWillTerminate(_ notification: Notification) {
        timer?.invalidate()
    }
}

@main
@MainActor
private enum MenuApplication {
    static func main() {
        let app = NSApplication.shared
        guard let workerPath = Bundle.main.object(forInfoDictionaryKey: "OneLineWorkerDirectory") as? String else {
            fatalError("Missing worker directory. Build the menu bar app with server/menu-bar/build.sh.")
        }
        let logs = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Library/Logs/OneLine/server.log")
        let delegate = MenuController(workerDirectory: URL(fileURLWithPath: workerPath, isDirectory: true), logFile: logs)
        app.delegate = delegate
        withExtendedLifetime(delegate) { app.run() }
    }
}
