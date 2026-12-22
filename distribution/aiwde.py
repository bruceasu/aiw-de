"""Install and run AIWDE from a release ZIP. Requires Python 3.11 or later."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import venv


ROOT = Path(__file__).resolve().parent
PROGRAMS = {"plane": "plane-runtime", "worker": "workers/process-python", "secretary": "personal-secretary"}
PROFILES = {"full": list(PROGRAMS), "server": ["plane", "worker"], **{key: [key] for key in PROGRAMS}}
PYTHON = "Scripts/python.exe" if os.name == "nt" else "bin/python"
STATE = ".aiwde-install.json"


def java():
    home = os.environ.get("JAVA_HOME")
    command = str(Path(home) / "bin" / ("java.exe" if os.name == "nt" else "java")) if home else shutil.which("java")
    if not command or not Path(command).is_file():
        raise SystemExit("找不到 Java 25，请设置 JAVA_HOME。")
    info = subprocess.run([command, "-version"], stderr=subprocess.STDOUT, stdout=subprocess.PIPE, check=True)
    if not re.search(rb'version "25[.\-"]', info.stdout):
        raise SystemExit("请使用 Java 25，核对 JAVA_HOME 和 PATH。")
    return command


def checked_file(root, name, expected):
    path = root / name
    if (not path.is_file() or path.resolve() != path or not path.is_relative_to(root)
            or "\\" in name or ":" in name or Path(name).is_absolute()):
        raise SystemExit(f"文件缺失或路径无效 {name}")
    with path.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
            raise SystemExit(f"文件校验失败 {name}")
    return path


def interpreter(root, component):
    return root / PROGRAMS[component] / ".venv" / PYTHON


def write_config(root, components):
    if "plane" not in components:
        return
    for folder in ("data", "logs", "workspace", "jobs"):
        (root / folder).mkdir(mode=0o700, exist_ok=True)
    # Java properties accept Unicode escapes. Forward slashes work on Windows too.
    def value(path):
        return json.dumps(path.as_posix(), ensure_ascii=True)[1:-1]

    python = value(interpreter(root, "plane"))
    lines = [
        "server.address=${AIW_BIND_ADDRESS:127.0.0.1}",
        "server.port=${AIW_PORT:8080}",
        "logging.file.name=" + value(root / "logs/aiwde.log"),
        "aiwde.plane-runtime.python=" + python,
        "aiwde.model-pricing.python=" + python,
        "aiwde.model-pricing.collector-root=" + value(root / "plugins/price-collectors"),
        "aiwde.os-schedule.python=" + python,
        "aiwde.os-schedule.adapter=" + value(root / "scripts/os-schedule/manage.py"),
        "# Uncomment only after restricting write access to the approved jobs directory.",
        "#aiwde.os-schedule.script-directory=" + value(root / "jobs"),
    ]
    if "worker" in components:
        lines.append("aiwde.agent-factory.worker-root=" + value(root / PROGRAMS["worker"]))
    config = root / "application.properties"
    if not config.exists():
        config.write_text("\n".join(lines) + "\n", encoding="ascii")
    sqlite = root / "application-sqlite.properties"
    if not sqlite.exists():
        sqlite.write_text("spring.datasource.url=${AIW_DB_URL:jdbc:sqlite:" + value(root / "data/aiwde.db") + "}\n",
                          encoding="ascii")


def configure(root, state, args):
    components = state["components"]
    write_config(root, components)
    uv = shutil.which("uv")
    for name in components:
        directory = root / PROGRAMS[name]
        python = interpreter(root, name)
        print(f"准备 {name}  {python}", flush=True)
        if args.system_site_packages:
            venv.EnvBuilder(system_site_packages=True).create(directory / ".venv")
            imports = ["openai", "jwt", "cryptography"]
            if name != "plane":
                imports.append("agents")
            if name == "secretary" and state["desktop"]:
                imports.append("PySide6.QtWebEngineWidgets")
            subprocess.run([str(python), "-I", "-B", "-c", "import " + ", ".join(imports)], check=True)
            continue
        if not python.exists() or not args.no_deps:
            venv.EnvBuilder(with_pip=not uv and not args.no_deps).create(directory / ".venv")
        if args.no_deps:
            continue
        if uv:
            command = [uv, "pip", "install", "--python", str(python)]
            if args.offline or args.wheelhouse:
                command.append("--offline")
        else:
            command = [str(python), "-m", "pip", "install", "--disable-pip-version-check"]
            if args.offline:
                command.append("--no-index")
        if args.wheelhouse:
            command.extend(["--no-index", "--find-links", str(args.wheelhouse.resolve())])
        if name == "secretary" and state["desktop"]:
            command.extend(["-r", "requirements-desktop.txt"])
        subprocess.run([*command, "-r", "requirements.txt"], cwd=directory, check=True)
    if args.no_deps:
        print("已跳过 Python 依赖。使用 API、OAuth 或桌面前请先运行 configure。")
    print(f"安装目录 {root}\n进入该目录后运行 python aiwde.py status 查看组件。")


def install(args):
    components = PROFILES[args.profile]
    if args.desktop and "secretary" not in components:
        raise SystemExit("--desktop 仅可用于包含秘书的安装。")
    if "plane" in components:
        java()
    root = args.prefix.expanduser().resolve()
    if root.is_relative_to(ROOT) or (root.exists() and (not root.is_dir() or any(root.iterdir()))):
        raise SystemExit("请指定解压目录外的新目录或空目录。已有安装请使用 configure 或另选目录升级。")
    manifest = json.loads((ROOT / "manifest.json").read_text(encoding="utf-8"))
    files = {name: spec["sha256"] for name, spec in manifest["files"].items()
             if spec["component"] in [*components, "common"]}
    for name, digest in files.items():
        checked_file(ROOT, name, digest)
    root.mkdir(mode=0o700, parents=True, exist_ok=True)
    for name in files:
        target = root / name
        target.parent.mkdir(parents=True, exist_ok=True)
        with (ROOT / name).open("rb") as source, target.open("xb") as output:
            shutil.copyfileobj(source, output)
    state = {"version": manifest["version"], "components": components, "desktop": args.desktop, "files": files}
    (root / STATE).write_text(json.dumps(state, indent=2), encoding="utf-8")
    print(f"AIWDE {state['version']} 已复制到 {root}。如依赖安装中断，在该目录运行 python aiwde.py configure。")
    configure(root, state, args)


def start(state, component, no_browser):
    selected = "secretary" if component == "desktop" else component
    if selected not in state["components"] or (component == "desktop" and not state["desktop"]):
        raise SystemExit(f"当前安装未包含 {component}。")
    python = interpreter(ROOT, selected)
    if not python.is_file():
        raise SystemExit("缺少虚拟环境，请先运行 configure。")
    env = os.environ.copy()
    if component == "plane":
        directory = ROOT
        command = [java(), "--enable-native-access=ALL-UNNAMED", "-jar", "app.jar"]
        if no_browser:
            command.append("--no-browser")
        else:
            env.setdefault("AIWDE_DESKTOP_OPEN_BROWSER", "true")
        if "worker" in state["components"]:
            env["PATH"] = str(interpreter(ROOT, "worker").parent) + os.pathsep + env.get("PATH", "")
    else:
        directory = ROOT / PROGRAMS[selected]
        script = {"worker": "process_worker.py", "secretary": "main.py", "desktop": "pet/desktop_webview.py"}
        command = [str(python), script[component]]
        if component == "secretary":
            command.append("--no-browser")
    if os.name != "nt":
        os.chdir(directory)
        os.execve(command[0], command, env)
    # Windows delivers Ctrl+C to both processes. Let the application finish its shutdown.
    process = subprocess.Popen(command, cwd=directory, env=env)
    try:
        return process.wait()
    except KeyboardInterrupt:
        return process.wait()


def main():
    if sys.version_info < (3, 11):
        raise SystemExit("需要 Python 3.11 或更高版本。")
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    setup = commands.add_parser("install", help="安装到新目录")
    setup.add_argument("--prefix", required=True, type=Path)
    setup.add_argument("--profile", choices=PROFILES, default="full")
    setup.add_argument("--desktop", action="store_true", help="同时安装秘书桌面依赖")
    for command in (setup, commands.add_parser("configure", help="补齐配置与依赖，保留已有配置")):
        deps = command.add_mutually_exclusive_group()
        deps.add_argument("--wheelhouse", type=Path, help="只使用此目录中的离线依赖")
        deps.add_argument("--offline", action="store_true", help="只使用本机缓存，推荐使用 uv")
        deps.add_argument("--system-site-packages", action="store_true", help="复用当前 Python 已安装的依赖，不联网")
        deps.add_argument("--no-deps", action="store_true", help="仅创建环境，跳过 SDK 依赖")
    commands.add_parser("status", help="校验安装文件并列出组件和解释器")
    launch = commands.add_parser("start", help="前台启动一个组件，按 Ctrl+C 停止")
    launch.add_argument("component", choices=[*PROGRAMS, "desktop"])
    launch.add_argument("--no-browser", action="store_true", help="仅启动控制平面服务")
    interactive = commands.add_parser("open", help="打开控制平面桌面，必要时启动本机服务")
    interactive.add_argument("--windowed", action="store_true", help="以普通窗口打开")
    args = parser.parse_args()
    if args.action == "start" and args.no_browser and args.component != "plane":
        launch.error("--no-browser 适用于 start plane")
    if args.action == "install":
        install(args)
        return
    if not (ROOT / STATE).is_file():
        raise SystemExit("请先安装，再从安装目录运行此命令。")
    state = json.loads((ROOT / STATE).read_text(encoding="utf-8"))
    if args.action == "configure":
        configure(ROOT, state, args)
    elif args.action == "start":
        return start(state, args.component, args.no_browser)
    elif args.action == "open":
        if "plane" not in state["components"]:
            raise SystemExit("当前安装未包含控制平面。")
        python = interpreter(ROOT, "plane")
        if not python.is_file():
            raise SystemExit("缺少控制平面虚拟环境，请先运行 configure。")
        command = [str(python), "-B", str(ROOT / "desktop.py")]
        if args.windowed:
            command.append("--windowed")
        return subprocess.run(command, cwd=ROOT).returncode
    else:
        for name, digest in state["files"].items():
            checked_file(ROOT, name, digest)
        print(f"AIWDE {state['version']}  {len(state['files'])} 个发行文件校验通过")
        for name in state["components"]:
            path = interpreter(ROOT, name)
            print(f"{name}  {path}  {'OK' if path.is_file() else '缺少解释器'}")
        return int(any(not interpreter(ROOT, name).is_file() for name in state["components"]))


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, subprocess.CalledProcessError) as error:
        sys.exit(f"操作失败 {error}")
