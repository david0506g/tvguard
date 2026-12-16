import Foundation
import Combine
import CryptoKit

struct InstallOptions {
    var notifications = true
    var camera = true
    var battery = true
    var overlay = true
    var secureSettings = true
    var notificationListener = true
    var accessibility = true
}

/// Runs the ADB install flow against a TV on the local network.
/// All work happens on a serial background queue; UI state is published on the main thread.
final class InstallerModel: ObservableObject {
    @Published private(set) var log: String = ""
    @Published private(set) var status: String = "等待开始"
    @Published private(set) var running: Bool = false
    @Published private(set) var latestMessage: String = "安装时检查最新版"
    @Published private(set) var checkingLatest: Bool = false

    private let queue = DispatchQueue(label: "com.muyang.tvguard.installer", qos: .userInitiated)
    private let lock = NSLock()
    private var preparedADBURL: URL?
    private var cancelled = false
    private var process: Process?

    private let packageName = "com.muyang.tvguard"
    private let notificationListener = "com.muyang.tvguard/com.muyang.tvguard.revival.RevivalListener"
    private let accessibilityService = "com.muyang.tvguard/com.muyang.tvguard.LockAccessibilityService"
    // Keep our adb server separate from Android Studio / other stale servers.
    private let adbServerPort = "5038"

    // MARK: - Public actions

    func start(host: String, port: String, options: InstallOptions = InstallOptions(), localAPK: URL? = nil) {
        guard !running else { return }
        guard let target = Self.makeTarget(host: host, port: port) else {
            status = "IP / 端口格式不正确"
            return
        }
        setCancelled(false)
        log = ""
        status = "准备中"
        running = true
        queue.async { [weak self] in
            self?.performInstall(target: target, options: options, localAPK: localAPK)
        }
    }

    func cancel() {
        setCancelled(true)
        currentProcess?.terminate()
        appendLog("正在取消…")
        DispatchQueue.main.async {
            guard self.running else { return }
            self.status = "已取消"
            self.running = false
        }
    }

    func clearLog() {
        log = ""
    }

    // MARK: - Install flow

    private func performInstall(target: String, options: InstallOptions, localAPK: URL?) {
        guard prepareADB() != nil else { fail("内置 adb 缺失，请重新下载完整安装包。"); return }

        appendLog("护苗屏锁安装助手")
        appendLog("目标电视：\(target)")
        appendLog("")

        setStatus("启动 ADB")
        guard startADBServer() else {
            fail("ADB 服务启动失败。请重试，或把电视重启后再连接。")
            return
        }
        appendLog("ADB 服务已启动。")
        var result: (code: Int32, output: String) = (0, "")
        if isCancelled { return }

        setStatus("连接电视")
        appendLog("正在连接 \(target)…")
        result = runADB(["connect", target], timeout: 30)
        logOutput(result.output)
        let connectText = result.output.lowercased()
        if result.code != 0 || connectText.contains("failed") || connectText.contains("cannot") || connectText.contains("unable") {
            fail("连接失败：请确认电视已开启 ADB 网络调试，并和电脑在同一局域网。")
            return
        }
        if isCancelled { return }

        setStatus("等待电视授权")
        appendLog("等待电视允许调试…")
        var ready = false
        var hinted = false
        for _ in 0..<40 {
            if isCancelled { return }
            result = runADB(["devices"], timeout: 20)
            switch deviceState(result.output, target: target) {
            case .device:
                ready = true
            case .unauthorized:
                if !hinted {
                    appendLog("电视尚未授权调试：请看电视屏幕，用遥控器点击「允许 / 确定」。")
                    hinted = true
                }
            case .offline, .absent:
                break
            }
            if ready { break }
            Thread.sleep(forTimeInterval: 1.5)
        }
        if !ready {
            fail("等待电视授权超时（约 60 秒）。")
            return
        }
        if isCancelled { return }

        setStatus("准备安装包")
        appendLog("")
        guard let apk = resolveAPK(localAPK: localAPK) else { fail("没有可用的 APK。"); return }
        appendLog("安装包：\(apk.lastPathComponent)")
        setStatus("安装 APK")
        appendLog("电视已连接，开始安装 TVGuard…")
        result = runADB(["-s", target, "install", "-r", "-g", apk.path], timeout: 300)
        logOutput(result.output)
        var installOK = result.code == 0
            && !result.output.contains("Failure")
            && !result.output.lowercased().contains("failed")
            && result.output.lowercased().contains("success")
        if !installOK && !isCancelled {
            appendLog("首次安装未成功，改用非流式安装重试…")
            result = runADB(["-s", target, "install", "--no-streaming", "-r", "-g", apk.path], timeout: 300)
            logOutput(result.output)
            installOK = result.code == 0
                && !result.output.contains("Failure")
                && !result.output.lowercased().contains("failed")
                && result.output.lowercased().contains("success")
        }
        if !installOK {
            fail("APK 安装失败。")
            return
        }
        if isCancelled { return }

        setStatus("授予额外权限")
        grantBasePermissions(target: target, options: options)
        if isCancelled { return }

        if options.notificationListener {
            setStatus("启用快速复活")
            configureNotificationListener(target: target)
        }
        if options.accessibility {
            setStatus("启用防逃逸看护")
            configureAccessibility(target: target)
        }
        if isCancelled { return }

        setStatus("启动电视端")
        result = runADB(["-s", target, "shell", "am", "start", "-n", "\(packageName)/.MainActivity"], timeout: 30)
        logOutput(result.output)
        if options.secureSettings {
            verifyWriteSecureSettings(target: target)
        }

        appendLog("")
        appendLog("安装与基础授权完成。")
        appendLog("请在电视上打开「护苗屏锁 / 护苗屏锁」，设置 6 位密码。")
        appendLog("再打开小程序「护苗屏锁」扫码绑定电视。")
        finish(status: "完成")
    }

    private func grantBasePermissions(target: String, options: InstallOptions) {
        var commands: [[String]] = []
        if options.notifications {
            commands.append(["shell", "pm", "grant", packageName, "android.permission.POST_NOTIFICATIONS"])
        }
        if options.camera {
            commands.append(["shell", "pm", "grant", packageName, "android.permission.CAMERA"])
        }
        if options.secureSettings {
            commands.append(["shell", "pm", "grant", packageName, "android.permission.WRITE_SECURE_SETTINGS"])
        }
        if options.overlay {
            commands.append(["shell", "appops", "set", packageName, "SYSTEM_ALERT_WINDOW", "allow"])
            commands.append(["shell", "appops", "set", packageName, "ACCESS_RESTRICTED_SETTINGS", "allow"])
        }
        if options.battery {
            commands.append(contentsOf: [
                ["shell", "dumpsys", "deviceidle", "whitelist", "+\(packageName)"],
                ["shell", "am", "set-standby-bucket", packageName, "active"],
                ["shell", "cmd", "appops", "set", packageName, "START_FOREGROUND", "allow"],
                ["shell", "cmd", "appops", "set", packageName, "RUN_IN_BACKGROUND", "allow"],
                ["shell", "appops", "set", packageName, "APP_AUTO_START", "allow"],
                ["shell", "appops", "set", packageName, "APP_ASSOC_START", "allow"],
                ["shell", "appops", "set", packageName, "AUTO_START", "allow"],
                ["shell", "appops", "set", packageName, "ASSOC_START", "allow"]
            ])
        }
        if commands.isEmpty {
            appendLog("未勾选额外权限，跳过授权。")
            return
        }
        var ignored = 0
        for command in commands {
            if isCancelled { return }
            let result = runADB(["-s", target] + command, timeout: 30)
            if result.code != 0 { ignored += 1 }
        }
        appendLog(ignored == 0 ? "额外权限已授予。" : "额外权限已授予（\(ignored) 项被系统忽略）。")
    }

    private func configureNotificationListener(target: String) {
        _ = runADB(["-s", target, "shell", "cmd", "notification", "allow_listener", notificationListener], timeout: 30)
        let current = runADB(["-s", target, "shell", "settings", "get", "secure", "enabled_notification_listeners"], timeout: 30)
            .output.trimmingCharacters(in: .whitespacesAndNewlines)
        if !current.contains(notificationListener) {
            var value = current == "null" ? "" : current
            value = value.isEmpty ? notificationListener : value + ":" + notificationListener
            _ = runADB(["-s", target, "shell", "settings", "put", "secure", "enabled_notification_listeners", value], timeout: 30)
        }
        let check = runADB(["-s", target, "shell", "settings", "get", "secure", "enabled_notification_listeners"], timeout: 30).output
        if check.contains(notificationListener) {
            appendLog("通知监听：已授权（快速复活生效）。")
        } else {
            appendLog("提示：通知监听未确认，快速复活可能不生效，可在电视设置页检查。")
        }
    }

    private func configureAccessibility(target: String) {
        let current = runADB(["-s", target, "shell", "settings", "get", "secure", "enabled_accessibility_services"], timeout: 30)
            .output.trimmingCharacters(in: .whitespacesAndNewlines)
        if !current.contains(accessibilityService) {
            var value = current == "null" ? "" : current
            value = value.isEmpty ? accessibilityService : value + ":" + accessibilityService
            _ = runADB(["-s", target, "shell", "settings", "put", "secure", "enabled_accessibility_services", value], timeout: 30)
        }
        _ = runADB(["-s", target, "shell", "settings", "put", "secure", "accessibility_enabled", "1"], timeout: 30)
        let check = runADB(["-s", target, "shell", "settings", "get", "secure", "enabled_accessibility_services"], timeout: 30).output
        if check.contains(accessibilityService) {
            appendLog("防逃逸看护：已启用。")
        } else {
            appendLog("提示：无障碍未确认，请在电视设置中手动开启「防逃逸看护」。")
        }
    }

    private func verifyWriteSecureSettings(target: String) {
        let dump = runADB(["-s", target, "shell", "dumpsys", "package", packageName], timeout: 30).output
        if dump.contains("WRITE_SECURE_SETTINGS: granted=true") {
            appendLog("WRITE_SECURE_SETTINGS：已授予。")
        } else {
            appendLog("提示：WRITE_SECURE_SETTINGS 未确认，无障碍被系统杀掉后可能无法自动恢复。")
        }
    }

    // MARK: - Latest release

    private struct LatestRelease {
        let version: String
        let apkURL: URL
        let shaURL: URL?
    }

    func refreshLatest() {
        if checkingLatest { return }
        checkingLatest = true
        latestMessage = "检查最新版…"
        DispatchQueue.global(qos: .utility).async { [weak self] in
            guard let self else { return }
            let info = self.fetchLatest()
            DispatchQueue.main.async {
                self.checkingLatest = false
                guard let info else {
                    self.latestMessage = "网络不可用：安装时需要联网下载 APK"
                    return
                }
                self.latestMessage = "最新版 \(info.version)，安装时自动下载"
            }
        }
    }

    private func resolveAPK(localAPK: URL?) -> URL? {
        if let localAPK {
            guard FileManager.default.fileExists(atPath: localAPK.path) else {
                appendLog("本地 APK 不存在：\(localAPK.path)")
                return nil
            }
            appendLog("使用本地 APK。")
            return localAPK
        }
        appendLog("检查 Gitee 最新版本…")
        guard let info = fetchLatest() else {
            appendLog("检查最新版失败；安装助手需要联网下载 APK。")
            return nil
        }
        appendLog("最新版本：\(info.version)")
        if let downloaded = download(info) {
            appendLog("已下载并校验 \(info.version)。")
            return downloaded
        }
        appendLog("下载失败；安装助手需要联网下载 APK。")
        return nil
    }

    private func fetchLatest() -> LatestRelease? {
        guard let url = URL(string: "https://gitee.com/api/v5/repos/david0506/tvguard/releases?per_page=100") else {
            return nil
        }
        var request = URLRequest(url: url)
        request.timeoutInterval = 15
        let semaphore = DispatchSemaphore(value: 0)
        var result: LatestRelease?
        URLSession.shared.dataTask(with: request) { data, _, _ in
            defer { semaphore.signal() }
            guard let data,
                  let list = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]] else { return }
            var best: LatestRelease?
            for release in list {
                if (release["prerelease"] as? Bool) == true { continue }
                guard let tag = release["tag_name"] as? String else { continue }
                let assets = release["assets"] as? [[String: Any]] ?? []
                let version = tag.hasPrefix("v") ? String(tag.dropFirst()) : tag
                let apk = assets.first(where: { ($0["name"] as? String) == "TVGuard-\(version).apk" })
                    ?? assets.first(where: {
                        guard let name = $0["name"] as? String else { return false }
                        return name.hasPrefix("TVGuard-") && name.hasSuffix(".apk")
                            && !name.contains("Installer")
                    })
                guard let apk,
                      let apkString = apk["browser_download_url"] as? String,
                      let apkURL = URL(string: apkString) else { continue }
                let sha = assets.first(where: { ($0["name"] as? String) == "TVGuard-\(version).sha256" })
                    ?? assets.first(where: { ($0["name"] as? String)?.hasSuffix(".sha256") == true })
                let shaURL = (sha?["browser_download_url"] as? String).flatMap(URL.init(string:))
                let candidate = LatestRelease(version: version, apkURL: apkURL, shaURL: shaURL)
                if best == nil || self.versionGreater(candidate.version, than: best!.version) {
                    best = candidate
                }
            }
            result = best
        }.resume()
        _ = semaphore.wait(timeout: .now() + 20)
        return result
    }

    private func download(_ info: LatestRelease) -> URL? {
        let fm = FileManager.default
        guard let caches = fm.urls(for: .cachesDirectory, in: .userDomainMask).first else { return nil }
        let dir = caches.appendingPathComponent("TVGuard", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        let target = dir.appendingPathComponent("TVGuard-\(info.version).apk")
        if fm.fileExists(atPath: target.path) {
            if let expected = expectedSHA(info.shaURL), (try? verifySHA(target, expected: expected)) == true {
                return target
            }
            try? fm.removeItem(at: target)
        }

        appendLog("正在下载 \(info.version)…")
        setStatus("下载最新 APK 0%")
        let delegate = DownloadDelegate()
        var lastPercent = -1
        var lastLoggedPercent = -1
        var lastLoggedMB = -1
        delegate.onProgress = { [weak self] written, expected in
            guard let self else { return }
            if expected > 0 {
                let percent = min(100, max(0, Int((Double(written) / Double(expected)) * 100)))
                if percent != lastPercent {
                    lastPercent = percent
                    self.setStatus("下载最新 APK \(percent)%")
                }
                if percent / 10 != lastLoggedPercent / 10 {
                    lastLoggedPercent = percent
                    self.appendLog("下载进度：\(percent)%")
                }
            } else {
                let mb = Int(written / (1024 * 1024))
                if mb / 5 != lastLoggedMB / 5 {
                    lastLoggedMB = mb
                    self.appendLog("已下载 \(mb) MB")
                }
            }
        }
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 60
        config.timeoutIntervalForResource = 300
        let session = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
        let task = session.downloadTask(with: info.apkURL)
        task.resume()
        let finished = delegate.wait(timeout: 300)
        if !finished {
            task.cancel()
            session.invalidateAndCancel()
            appendLog("下载超时。")
            return nil
        }
        session.finishTasksAndInvalidate()
        if let error = delegate.error {
            appendLog("下载失败：\(error.localizedDescription)")
            return nil
        }
        guard let data = delegate.data else {
            appendLog("下载失败：没有收到 APK 数据。")
            return nil
        }
        setStatus("校验 APK")
        guard let expected = expectedSHA(info.shaURL), sha256Hex(data) == expected else {
            appendLog("APK SHA-256 校验失败。")
            return nil
        }
        do {
            try data.write(to: target, options: .atomic)
            appendLog("下载完成，SHA-256 校验通过。")
            return target
        } catch {
            appendLog("写入 APK 失败：\(error.localizedDescription)")
            return nil
        }
    }

    private func expectedSHA(_ url: URL?) -> String? {
        guard let url,
              let text = try? String(contentsOf: url, encoding: .utf8) else { return nil }
        return text.split(whereSeparator: { $0 == " " || $0 == "\t" || $0 == "\r" || $0 == "\n" })
            .first.map { $0.lowercased() }
    }

    private func verifySHA(_ url: URL, expected: String) throws -> Bool {
        guard let data = try? Data(contentsOf: url) else { return false }
        return sha256Hex(data) == expected
    }

    private func sha256Hex(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    private func versionGreater(_ lhs: String, than rhs: String) -> Bool {
        let a = lhs.split(separator: ".").map { Int($0) ?? 0 }
        let b = rhs.split(separator: ".").map { Int($0) ?? 0 }
        for i in 0..<max(a.count, b.count) {
            let x = i < a.count ? a[i] : 0
            let y = i < b.count ? b[i] : 0
            if x != y { return x > y }
        }
        return false
    }

    // MARK: - ADB helpers

    /// Start the adb server with stdout/stderr detached. If the server inherits
    /// the installer's pipe, macOS kills it after the client exits (SIGPIPE),
    /// which makes the device disappear before install starts.
    private func startADBServer() -> Bool {
        // Always replace our own server; a stale server can report "No route to host"
        // even when the TV is reachable and the phone installer works.
        _ = runDetachedADB(["kill-server"])
        return runDetachedADB(["start-server"])
    }

    private func runDetachedADB(_ arguments: [String]) -> Bool {
        guard let adb = preparedADBURL ?? bundledADBURL else { return false }
        let task = Process()
        task.executableURL = adb
        task.arguments = ["-P", adbServerPort] + arguments
        task.standardOutput = FileHandle.nullDevice
        task.standardError = FileHandle.nullDevice
        task.standardInput = FileHandle.nullDevice
        var environment = ProcessInfo.processInfo.environment
        environment["LC_ALL"] = "en_US.UTF-8"
        environment["LANG"] = "en_US.UTF-8"
        environment["ADB_MDNS"] = "0"
        task.environment = environment
        do {
            try task.run()
            task.waitUntilExit()
            return task.terminationStatus == 0
        } catch {
            return false
        }
    }

    private func runADB(_ arguments: [String], timeout: TimeInterval) -> (code: Int32, output: String) {
        guard let adb = preparedADBURL ?? bundledADBURL else { return (-1, "内置 adb 不存在") }
        let task = Process()
        task.executableURL = adb
        task.arguments = ["-P", adbServerPort] + arguments
        let pipe = Pipe()
        task.standardOutput = pipe
        task.standardError = pipe
        task.standardInput = FileHandle.nullDevice

        var environment = ProcessInfo.processInfo.environment
        environment["LC_ALL"] = "en_US.UTF-8"
        environment["LANG"] = "en_US.UTF-8"
        environment["ADB_MDNS"] = "0"
        task.environment = environment

        let semaphore = DispatchSemaphore(value: 0)
        task.terminationHandler = { _ in semaphore.signal() }

        setCurrentProcess(task)
        do {
            try task.run()
        } catch {
            setCurrentProcess(nil)
            return (-1, "启动 adb 失败：\(error.localizedDescription)")
        }

        var timedOut = false
        if semaphore.wait(timeout: .now() + timeout) == .timedOut {
            timedOut = true
            task.terminate()
            _ = semaphore.wait(timeout: .now() + 3)
        }
        let data = pipe.fileHandleForReading.readDataToEndOfFile()
        setCurrentProcess(nil)
        let output = String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
        return (timedOut ? -2 : task.terminationStatus, output)
    }

    private enum DeviceState {
        case device, unauthorized, offline, absent
    }

    private func deviceState(_ output: String, target: String) -> DeviceState {
        for rawLine in output.split(separator: "\n") {
            let line = rawLine.trimmingCharacters(in: .whitespaces)
            guard line.hasPrefix(target) else { continue }
            if line.contains("unauthorized") { return .unauthorized }
            if line.contains("offline") { return .offline }
            if line.hasSuffix("device") || line.contains("\tdevice") { return .device }
        }
        return .absent
    }

    static func makeTarget(host rawHost: String, port rawPort: String) -> String? {
        let host = rawHost.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !host.isEmpty else { return nil }
        let allowed = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.-:")
        guard host.unicodeScalars.allSatisfy({ allowed.contains($0) }) else { return nil }
        if host.contains(":") { return host }
        let port = Int(rawPort.trimmingCharacters(in: .whitespacesAndNewlines)) ?? 5555
        guard (1...65535).contains(port) else { return nil }
        return "\(host):\(port)"
    }

    private var bundledADBURL: URL? {
        guard let base = Bundle.main.resourceURL else { return nil }
        let url = base.appendingPathComponent("runtime/adb/adb")
        return FileManager.default.isExecutableFile(atPath: url.path) ? url : nil
    }

    /// Copy adb out of the app bundle and strip com.apple.quarantine.
    /// A quarantined adb starts its fork-server, crashes, and makes installs fail
    /// with an empty "failed to install" message on macOS.
    private func prepareADB() -> URL? {
        if let preparedADBURL, FileManager.default.isExecutableFile(atPath: preparedADBURL.path) {
            stripQuarantine(preparedADBURL)
            return preparedADBURL
        }
        guard let source = bundledADBURL else { return nil }
        let fm = FileManager.default
        guard let caches = fm.urls(for: .cachesDirectory, in: .userDomainMask).first else {
            stripQuarantine(source)
            preparedADBURL = source
            return source
        }
        let dir = caches.appendingPathComponent("TVGuard/runtime", isDirectory: true)
        let dest = dir.appendingPathComponent("adb")
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)

        var copy = !fm.isExecutableFile(atPath: dest.path)
        if let srcSize = (try? fm.attributesOfItem(atPath: source.path)[.size] as? NSNumber)?.int64Value,
           let dstSize = (try? fm.attributesOfItem(atPath: dest.path)[.size] as? NSNumber)?.int64Value,
           srcSize != dstSize {
            copy = true
        }
        if copy {
            try? fm.removeItem(at: dest)
            let ditto = Process()
            ditto.executableURL = URL(fileURLWithPath: "/usr/bin/ditto")
            ditto.arguments = ["--noqtn", source.path, dest.path]
            try? ditto.run()
            ditto.waitUntilExit()
            if !fm.isExecutableFile(atPath: dest.path) {
                try? fm.copyItem(at: source, to: dest)
            }
            try? fm.setAttributes([.posixPermissions: 0o755], ofItemAtPath: dest.path)
        }
        stripQuarantine(dest)
        guard fm.isExecutableFile(atPath: dest.path) else { return nil }
        preparedADBURL = dest
        return dest
    }

    private func stripQuarantine(_ url: URL) {
        let xattr = Process()
        xattr.executableURL = URL(fileURLWithPath: "/usr/bin/xattr")
        xattr.arguments = ["-d", "com.apple.quarantine", url.path]
        try? xattr.run()
        xattr.waitUntilExit()
    }

    // MARK: - State helpers

    private var isCancelled: Bool {
        lock.lock()
        defer { lock.unlock() }
        return cancelled
    }

    private func setCancelled(_ value: Bool) {
        lock.lock()
        cancelled = value
        lock.unlock()
    }

    private var currentProcess: Process? {
        lock.lock()
        defer { lock.unlock() }
        return process
    }

    private func setCurrentProcess(_ value: Process?) {
        lock.lock()
        process = value
        lock.unlock()
    }

    private func appendLog(_ text: String) {
        DispatchQueue.main.async {
            var next = self.log.isEmpty ? text : self.log + "\n" + text
            if next.count > 200_000 {
                next = String(next.suffix(150_000))
            }
            self.log = next
        }
    }

    private func logOutput(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        appendLog(trimmed)
    }

    private func setStatus(_ text: String) {
        DispatchQueue.main.async { self.status = text }
    }

    private func finish(status text: String) {
        DispatchQueue.main.async {
            guard self.running else { return }
            self.status = text
            self.running = false
        }
    }

    private func fail(_ message: String) {
        appendLog("✗ " + message)
        finish(status: "失败")
    }


private final class DownloadDelegate: NSObject, URLSessionDownloadDelegate {
    var onProgress: ((Int64, Int64) -> Void)?
    var data: Data?
    var error: Error?
    private let semaphore = DispatchSemaphore(value: 0)

    func wait(timeout: TimeInterval) -> Bool {
        semaphore.wait(timeout: .now() + timeout) == .success
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask,
                    didWriteData bytesWritten: Int64, totalBytesWritten: Int64,
                    totalBytesExpectedToWrite: Int64) {
        onProgress?(totalBytesWritten, totalBytesExpectedToWrite)
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask,
                    didFinishDownloadingTo location: URL) {
        data = try? Data(contentsOf: location)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        self.error = error
        semaphore.signal()
    }
}
}
