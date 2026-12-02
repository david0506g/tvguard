#!/usr/bin/python3
"""Encrypted export/import for a project's local private configuration.

Generic behaviour:
  * explicitly configured paths (PROJECT/.private-config.json), or
  * auto-discovery of common secret/config patterns and private/ directories.

Each file is stored with its project-relative path, SHA-256 and size in a
manifest.  The bundle is encrypted with OpenSSL AES-256-CBC + PBKDF2.
On macOS, .p12/.pfx identities are installed into the login keychain only when
the matching code-signing identity is not already present.
"""

import argparse
import fnmatch
import getpass
import glob
import hashlib
import json
import os
import platform
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
from pathlib import Path

FORMAT = 1
CONFIG_NAME = ".private-config.json"
OPENSSL_ITER = "200000"
CERT_SUFFIXES = {".p12", ".pfx"}

# Used only when the project has no .private-config.json.
DEFAULT_PATTERNS = [
    ".env", ".env.*", "*.env",
    "local.properties", "local.env",
    "config.local.js", "config.local.ts", "config.local.*",
    "project.private.config.json",
    "secrets.*", "credentials.*", "*.secret", "*.secrets",
    "id_rsa", "id_ed25519", "*.pem", "*.key",
    "*.jks", "*.keystore", "keystore-password*.txt",
    "*.p12", "*.pfx", "*.cer", "*.mobileprovision",
    "*.tfvars", "*.tfstate", "*.tfstate.backup",
]
DEFAULT_DIRS = ("private", ".secrets", "secrets", "certs")
EXCLUDE_DIRS = {
    ".git", ".hg", ".svn", "node_modules", "bower_components",
    "build", "dist", "out", "target", "vendor", "Pods", "DerivedData",
    ".venv", "venv", "env", "__pycache__", ".gradle", ".idea", ".vscode",
    ".cache", ".next", ".nuxt", "coverage", "tmp", "temp",
    "android/tools", "windows/.cache", "windows/.native-build", "macos/build",
}
EXCLUDE_PATTERNS = ["*.example", "*.sample", "*.template", "*.md", "*.rst",
                    "*.lock", "*.log", ".DS_Store"]


def log(message):
    print(message, flush=True)


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def project_root(value):
    root = Path(value).expanduser().resolve()
    if not root.is_dir():
        raise SystemExit("项目文件夹不存在: %s" % root)
    return root


def safe_relative(value):
    if not value or value.startswith("/") or value.startswith("\\"):
        raise SystemExit("非法路径: %s" % value)
    path = Path(value)
    if ".." in path.parts:
        raise SystemExit("非法路径: %s" % value)
    return path.as_posix()


def is_tracked(root, relative):
    try:
        proc = subprocess.run(
            ["git", "-C", str(root), "ls-files", "--error-unmatch", relative],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        return proc.returncode == 0
    except FileNotFoundError:
        return False


def identity_hint(relative):
    name = Path(relative).stem.lower()
    if "developer" in name:
        return "Developer ID Application"
    if "development" in name or "apple" in name:
        return "Apple Development"
    return ""


def matches(relative, patterns):
    name = Path(relative).name
    for pattern in patterns:
        if fnmatch.fnmatch(relative, pattern) or fnmatch.fnmatch(name, pattern):
            return True
        # fnmatch does not let **/ match zero directories; also test the
        # pattern with **/ removed so private/**/*.md excludes private/x.md.
        simplified = pattern.replace("**/", "")
        if simplified != pattern and (
                fnmatch.fnmatch(relative, simplified) or fnmatch.fnmatch(name, simplified)):
            return True
    return False


def excluded(relative):
    for part in Path(relative).parts:
        if part in EXCLUDE_DIRS:
            return True
    return matches(relative, EXCLUDE_PATTERNS)


def config_paths(root):
    config = root / CONFIG_NAME
    if not config.is_file():
        return None
    try:
        data = json.loads(config.read_text(encoding="utf-8"))
    except Exception as exc:
        raise SystemExit("无法读取 %s: %s" % (CONFIG_NAME, exc))
    include = data.get("include") or []
    exclude = data.get("exclude") or []
    return include, exclude


def discover(root):
    configured = config_paths(root)
    found = {}
    if configured is not None:
        include, exclude = configured
        for pattern in include:
            for path in glob.glob(str(root / pattern), recursive=True):
                candidate = Path(path)
                if not candidate.is_file() or candidate.is_symlink():
                    continue
                relative = candidate.relative_to(root).as_posix()
                if matches(relative, exclude):
                    continue
                found[relative] = candidate
        source = CONFIG_NAME
    else:
        for path in root.rglob("*"):
            if path.is_symlink() or not path.is_file():
                continue
            relative = path.relative_to(root).as_posix()
            if excluded(relative):
                continue
            parts = Path(relative).parts
            in_private = any(part in DEFAULT_DIRS for part in parts[:-1])
            if in_private or matches(relative, DEFAULT_PATTERNS):
                found[relative] = path
        source = "auto-discovery"
    return [found[rel] for rel in sorted(found)], source


def copy_file(source, destination):
    destination.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(source, destination)
    try:
        os.chmod(destination, 0o600)
    except OSError:
        pass


def make_manifest(root, files, source):
    entries = []
    for path in files:
        relative = path.relative_to(root).as_posix()
        entry = {
            "path": safe_relative(relative),
            "sha256": sha256(path),
            "size": path.stat().st_size,
            "tracked": is_tracked(root, relative),
        }
        if path.suffix.lower() in CERT_SUFFIXES:
            entry["kind"] = "certificate"
            hint = identity_hint(relative)
            if hint:
                entry["identity_hint"] = hint
        entries.append(entry)
    return {
        "format": FORMAT,
        "tool": "private-config",
        "created_at": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "project": root.name,
        "platform": platform.system(),
        "source": source,
        "files": entries,
        "notes": "Contains private configuration. Keep this archive encrypted and offline.",
    }


def openssl():
    found = shutil.which("openssl")
    if not found:
        raise SystemExit("找不到 openssl；请安装 OpenSSL 后重试。")
    return found


def run_openssl(args, password):
    cmd = [openssl()] + args + ["-pass", "stdin"]
    proc = subprocess.run(
        cmd, input=(password + "\n").encode("utf-8"),
        stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if proc.returncode != 0:
        detail = proc.stderr.decode("utf-8", "replace").strip()
        raise SystemExit("加密/解密失败: %s" % (detail or "openssl error"))


def export_bundle(root, output, password):
    files, source = discover(root)
    if not files:
        raise SystemExit("没有找到可导出的敏感/参数文件。可在项目根目录添加 %s。" % CONFIG_NAME)
    output = Path(output).expanduser().resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    temp = Path(tempfile.mkdtemp(prefix="private-config-export-"))
    try:
        stage = temp / "bundle"
        stage.mkdir()
        for path in files:
            relative = path.relative_to(root).as_posix()
            copy_file(path, stage / "files" / relative)
        manifest = make_manifest(root, files, source)
        (stage / "manifest.json").write_text(
            json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
        tarball = temp / "payload.tar.gz"
        with tarfile.open(tarball, "w:gz") as tar:
            tar.add(stage, arcname=".")
        run_openssl(
            ["enc", "-aes-256-cbc", "-salt", "-pbkdf2", "-iter", OPENSSL_ITER,
             "-md", "sha256", "-in", str(tarball), "-out", str(output)],
            password)
        try:
            os.chmod(output, 0o600)
        except OSError:
            pass
        log("来源: %s，共 %d 个文件。" % (source, len(files)))
        for path in files:
            relative = path.relative_to(root).as_posix()
            flag = "  [警告: 已被 git 跟踪]" if is_tracked(root, relative) else ""
            log("  " + relative + flag)
        log("加密归档: %s" % output)
        log("请把归档放在加密磁盘/密码管理器中，不要提交到 git。")
    finally:
        shutil.rmtree(temp, ignore_errors=True)


def extract_safely(tarball, destination):
    with tarfile.open(tarball, "r:gz") as tar:
        for member in tar.getmembers():
            name = Path(member.name)
            if name.is_absolute() or ".." in name.parts:
                raise SystemExit("归档中包含非法路径: %s" % member.name)
            if member.issym() or member.islnk():
                raise SystemExit("归档中包含链接，已拒绝: %s" % member.name)
        tar.extractall(destination)


def inside(root, path):
    try:
        return os.path.commonpath([str(root.resolve()), str(path.resolve())]) == str(root.resolve())
    except ValueError:
        return False


def keychain_identities():
    security = shutil.which("security") or "/usr/bin/security"
    proc = subprocess.run([security, "find-identity", "-v", "-p", "codesigning"],
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    return proc.stdout.decode("utf-8", "replace")


def identity_exists(hint):
    if platform.system() != "Darwin":
        return False
    output = keychain_identities()
    if hint:
        return hint.lower() in output.lower()
    return ("Developer ID Application" in output
            or "Apple Development" in output)


def install_p12(path, password):
    security = shutil.which("security") or "/usr/bin/security"
    keychain = Path.home() / "Library/Keychains/login.keychain-db"
    cmd = [security, "import", str(path), "-k", str(keychain),
           "-P", password, "-T", "/usr/bin/codesign", "-T", "/usr/bin/security"]
    proc = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if proc.returncode != 0:
        raise RuntimeError(proc.stderr.decode("utf-8", "replace").strip()
                           or "security import failed")
    log("已导入证书: %s" % path.name)
    log("如系统弹窗，请允许 codesign/security 访问该私钥。")


def import_bundle(root, archive, password, skip_certs=False,
                  cert_password_cb=None, cert_password=None):
    archive = Path(archive).expanduser().resolve()
    if not archive.is_file():
        raise SystemExit("归档不存在: %s" % archive)
    temp = Path(tempfile.mkdtemp(prefix="private-config-import-"))
    try:
        tarball = temp / "payload.tar.gz"
        run_openssl(
            ["enc", "-d", "-aes-256-cbc", "-salt", "-pbkdf2", "-iter", OPENSSL_ITER,
             "-md", "sha256", "-in", str(archive), "-out", str(tarball)],
            password)
        extracted = temp / "extract"
        extracted.mkdir()
        extract_safely(tarball, extracted)
        manifest_path = extracted / "manifest.json"
        if not manifest_path.is_file():
            raise SystemExit("归档缺少 manifest.json。")
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        if manifest.get("format") != FORMAT:
            raise SystemExit("不支持的归档格式。")
        entries = manifest.get("files") or []
        for entry in entries:
            relative = safe_relative(entry["path"])
            staged = extracted / "files" / relative
            if not staged.is_file():
                raise SystemExit("归档缺少文件: %s" % relative)
            if sha256(staged) != entry.get("sha256"):
                raise SystemExit("文件校验失败: %s" % relative)

        backup_root = Path.home() / ".private-config-backups" / (
            "%s-%s" % (root.name, time.strftime("%Y%m%d-%H%M%S")))
        backup_root.mkdir(parents=True, exist_ok=True)
        try:
            os.chmod(backup_root, 0o700)
        except OSError:
            pass
        replaced = []
        for entry in entries:
            relative = safe_relative(entry["path"])
            staged = extracted / "files" / relative
            destination = root / relative
            if not inside(root, destination):
                raise SystemExit("目标路径越界: %s" % relative)
            if destination.exists():
                copy_file(destination, backup_root / relative)
            copy_file(staged, destination)
            try:
                os.chmod(destination, 0o600)
            except OSError:
                pass
            replaced.append(relative)
        log("已导入/替换 %d 个文件。" % len(replaced))
        for relative in replaced:
            log("  " + relative)
        log("原文件备份: %s" % backup_root)

        certs = [e for e in entries if Path(e["path"]).suffix.lower() in CERT_SUFFIXES]
        if not certs:
            log("归档中没有 .p12/.pfx 证书。")
        elif skip_certs:
            log("已跳过证书安装（--skip-certs）。")
        elif platform.system() != "Darwin":
            log("非 macOS，跳过证书安装。")
        else:
            for entry in certs:
                relative = safe_relative(entry["path"])
                hint = entry.get("identity_hint", "")
                if identity_exists(hint):
                    log("证书已存在，跳过: %s%s" % (
                        relative, (" [%s]" % hint) if hint else ""))
                    continue
                value = cert_password
                if value is None and cert_password_cb is not None:
                    value = cert_password_cb(Path(relative).name)
                if value is None and sys.stdin.isatty():
                    value = getpass.getpass(
                        "证书 %s 的密码（留空跳过）: " % Path(relative).name)
                if not value:
                    log("跳过证书: %s" % relative)
                    continue
                try:
                    install_p12(root / relative, value)
                except Exception as exc:
                    log("证书导入失败 %s: %s" % (relative, exc))
        log("提示：notary/keychain profile 不属于证书文件；如有公证配置，请在新机器单独重建。")
        log("导入完成。")
    finally:
        shutil.rmtree(temp, ignore_errors=True)


def read_password(confirm=False, from_stdin=False):
    if from_stdin:
        value = sys.stdin.readline().rstrip("\n")
        if not value:
            raise SystemExit("密码为空。")
        return value
    first = getpass.getpass("归档密码: ")
    if not first:
        raise SystemExit("密码为空。")
    if confirm:
        if getpass.getpass("再次输入归档密码: ") != first:
            raise SystemExit("两次密码不一致。")
    return first


def gui():
    try:
        import tkinter as tk
        from tkinter import filedialog, messagebox, scrolledtext, simpledialog
    except Exception as exc:
        raise SystemExit("tkinter 不可用（%s）；请使用命令行模式。" % exc)

    root = tk.Tk()
    root.title("项目敏感配置导入导出")
    root.geometry("740x500")
    root.minsize(640, 420)
    log_box = scrolledtext.ScrolledText(root, height=18, state="disabled")
    log_box.pack(fill="both", expand=True, padx=16, pady=(16, 8))

    def append(message):
        log_box.configure(state="normal")
        log_box.insert("end", message + "\n")
        log_box.see("end")
        log_box.configure(state="disabled")
        root.update_idletasks()

    def ask_password(confirm=False):
        first = simpledialog.askstring("归档密码", "输入加密密码:", show="*", parent=root)
        if not first:
            return None
        if confirm and simpledialog.askstring(
                "确认密码", "再次输入加密密码:", show="*", parent=root) != first:
            messagebox.showerror("密码不一致", "两次密码不一致。", parent=root)
            return None
        return first

    def on_export():
        project = filedialog.askdirectory(title="选择项目文件夹", parent=root)
        if not project:
            return
        output = filedialog.asksaveasfilename(
            title="保存加密归档", defaultextension=".private-backup",
            initialfile="PrivateConfig-%s.private-backup" % time.strftime("%Y%m%d"),
            filetypes=[("Private config", "*.private-backup"), ("All files", "*")],
            parent=root)
        if not output:
            return
        password = ask_password(confirm=True)
        if not password:
            return
        try:
            export_bundle(project_root(project), output, password)
            append("导出成功: %s" % output)
        except Exception as exc:
            append("导出失败: %s" % exc)
            messagebox.showerror("导出失败", str(exc), parent=root)

    def on_import():
        archive = filedialog.askopenfilename(
            title="选择加密归档",
            filetypes=[("Private config", "*.private-backup"), ("All files", "*")],
            parent=root)
        if not archive:
            return
        project = filedialog.askdirectory(title="选择项目文件夹", parent=root)
        if not project:
            return
        if not messagebox.askyesno(
                "确认导入", "将替换项目中的本地文件；原文件会备份到 ~/.private-config-backups。\n继续？",
                parent=root):
            return
        password = ask_password(confirm=False)
        if not password:
            return
        try:
            import_bundle(
                project_root(project), archive, password,
                cert_password_cb=lambda name: simpledialog.askstring(
                    "证书密码", "证书 %s 的密码（留空跳过）:" % name,
                    show="*", parent=root))
            append("导入成功。")
        except Exception as exc:
            append("导入失败: %s" % exc)
            messagebox.showerror("导入失败", str(exc), parent=root)

    bar = tk.Frame(root)
    bar.pack(fill="x", padx=16, pady=(0, 14))
    tk.Button(bar, text="导出敏感配置", width=16, command=on_export).pack(side="left")
    tk.Button(bar, text="导入敏感配置", width=16, command=on_import).pack(side="left", padx=10)
    tk.Label(bar, text="AES-256 加密；证书从 .p12/.pfx 按需安装。", fg="#666").pack(side="left", padx=10)
    append("选择项目文件夹，导出/导入本地参数文件。")
    append("没有 .private-config.json 时自动发现 .env、local.properties、private/、*.p12 等。")
    root.mainloop()


def main():
    parser = argparse.ArgumentParser(description="项目敏感配置导入导出")
    sub = parser.add_subparsers(dest="command")
    exp = sub.add_parser("export", help="导出加密归档")
    exp.add_argument("--project", required=True)
    exp.add_argument("--out", required=True)
    exp.add_argument("--password-stdin", action="store_true")
    imp = sub.add_parser("import", help="导入加密归档")
    imp.add_argument("--project", required=True)
    imp.add_argument("--archive", required=True)
    imp.add_argument("--password-stdin", action="store_true")
    imp.add_argument("--skip-certs", action="store_true")
    args = parser.parse_args()

    if not args.command:
        gui()
        return
    if args.command == "export":
        export_bundle(project_root(args.project), args.out,
                      read_password(confirm=True, from_stdin=args.password_stdin))
    elif args.command == "import":
        import_bundle(project_root(args.project), args.archive,
                      read_password(from_stdin=args.password_stdin),
                      skip_certs=args.skip_certs)


if __name__ == "__main__":
    main()
