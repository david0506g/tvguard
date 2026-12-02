import Foundation
import Combine

/// Runs the ADB install flow against a TV on the local network.
/// All work happens on a serial background queue; UI state is published on the main thread.
final class InstallerModel: ObservableObject {
    @Published private(set) var log: String = ""
    @Published private(set) var status: String = "等待开始"
    @Published private(set) var running: Bool = false

    private let queue = DispatchQueue(label: "com.muyang.tvguard.installer", qos: .userInitiated)
    private let lock = NSLock()
    private var cancelled = false
    private var process: Process?

    private let packageName = "com.muyang.tvguard"
    private let notificationListener = "com.muyang.tvguard/com.muyang.tvguard.revival.RevivalListener"
    private let accessibilityService = "com.muyang.tvguard/com.muyang.tvguard.LockAccessibilityService"

    // MARK: - Public actions

    func start(host: String, port: String) {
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
            self?.performInstall(target: target)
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

    private func performInstall(target: String) {
        guard adbURL != nil else { fail("内置 adb 缺失，请重新下载完整安装包。"); return }
        guard apkURL != nil else { fail("内置 APK 缺失，请重新下载完整安装包。"); return }

        appendLog("TVGuard 安装助手")
        appendLog("目标电视：\(target)")
        appendLog("")

        setStatus("启动 ADB")
        var result = runADB(["start-server"], timeout: 30)
        logOutput(result.output)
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

        setStatus("安装 APK")
        appendLog("")
        appendLog("电视已连接，开始安装 TVGuard…")
        guard let apk = apkURL else { fail("内置 APK 缺失。"); return }
        result = runADB(["-s", target, "install", "-r", "-g", apk.path], timeout: 300)
        logOutput(result.output)
        if result.code != 0 || result.output.contains("Failure") || result.output.lowercased().contains("failed") {
            fail("APK 安装失败。")
            return
        }
        if isCancelled { return }

        setStatus("授予基础权限")
        grantBasePermissions(target: target)
        if isCancelled { return }

        setStatus("启用快速复活")
        configureNotificationListener(target: target)
        configureAccessibility(target: target)
        if isCancelled { return }

        setStatus("启动电视端")
        result = runADB(["-s", target, "shell", "am", "start", "-n", "\(packageName)/.MainActivity"], timeout: 30)
        logOutput(result.output)
        verifyWriteSecureSettings(target: target)

        appendLog("")
        appendLog("安装与基础授权完成。")
        appendLog("请在电视上打开「电视守护 / 护苗屏锁」，设置 6 位密码。")
        appendLog("再打开小程序「护苗屏锁」扫码绑定电视。")
        finish(status: "完成")
    }

    private func grantBasePermissions(target: String) {
        let commands: [[String]] = [
            ["shell", "appops", "set", packageName, "SYSTEM_ALERT_WINDOW", "allow"],
            ["shell", "pm", "grant", packageName, "android.permission.POST_NOTIFICATIONS"],
            ["shell", "pm", "grant", packageName, "android.permission.CAMERA"],
            ["shell", "pm", "grant", packageName, "android.permission.WRITE_SECURE_SETTINGS"],
            ["shell", "appops", "set", packageName, "ACCESS_RESTRICTED_SETTINGS", "allow"],
            ["shell", "dumpsys", "deviceidle", "whitelist", "+\(packageName)"],
            ["shell", "am", "set-standby-bucket", packageName, "active"],
            ["shell", "cmd", "appops", "set", packageName, "START_FOREGROUND", "allow"],
            ["shell", "cmd", "appops", "set", packageName, "RUN_IN_BACKGROUND", "allow"],
            ["shell", "appops", "set", packageName, "APP_AUTO_START", "allow"],
            ["shell", "appops", "set", packageName, "APP_ASSOC_START", "allow"],
            ["shell", "appops", "set", packageName, "AUTO_START", "allow"],
            ["shell", "appops", "set", packageName, "ASSOC_START", "allow"]
        ]
        var ignored = 0
        for command in commands {
            if isCancelled { return }
            let result = runADB(["-s", target] + command, timeout: 30)
            if result.code != 0 { ignored += 1 }
        }
        appendLog(ignored == 0 ? "基础权限已授予。" : "基础权限已授予（\(ignored) 项被系统忽略）。")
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

    // MARK: - ADB helpers

    private func runADB(_ arguments: [String], timeout: TimeInterval) -> (code: Int32, output: String) {
        guard let adb = adbURL else { return (-1, "内置 adb 不存在") }
        let task = Process()
        task.executableURL = adb
        task.arguments = arguments
        let pipe = Pipe()
        task.standardOutput = pipe
        task.standardError = pipe
        task.standardInput = FileHandle.nullDevice

        var environment = ProcessInfo.processInfo.environment
        environment["LC_ALL"] = "en_US.UTF-8"
        environment["LANG"] = "en_US.UTF-8"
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

    private var adbURL: URL? {
        guard let base = Bundle.main.resourceURL else { return nil }
        let url = base.appendingPathComponent("runtime/adb/adb")
        return FileManager.default.isExecutableFile(atPath: url.path) ? url : nil
    }

    private var apkURL: URL? {
        guard let base = Bundle.main.resourceURL else { return nil }
        let url = base.appendingPathComponent("runtime/TVGuard-2.1.4.apk")
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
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
}
