"""Build a cross-platform AIWDE ZIP from this checkout and sibling component projects."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from zipfile import ZIP_DEFLATED, ZipFile


ROOT = Path(__file__).resolve().parents[1]
# Distribution archive paths stay stable; these map to independent source repositories.
WORKER = "workers/process-python/"
EXTERNAL_SOURCES = {
    "workers/process-python": ROOT.parent / "employ",
    "personal-secretary": ROOT.parent / "personal-secretary",
}
SHARED = ("__init__.py", "codex.py", "images.py", "support.py", "windows_process.py")
ADAPTERS = ("__init__.py", "manager_model.py", "model_runtime.py", "model_catalog.py",
            "model_auth_protocol.py", "oauth_primitives.py", "private_config.py",
            "desktop_launcher.py", "desktop_browser.py", "desktop_webview.py")
PROFILES = ("general-work.toml", "workspace-work.toml")


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def source_path(name):
    for prefix, repository in EXTERNAL_SOURCES.items():
        if name.startswith(prefix + "/"):
            return repository / name[len(prefix) + 1:]
    return ROOT / name


def source(name):
    path = source_path(name)
    if not path.is_file() or path.resolve() != path:
        raise SystemExit(f"Missing or redirected release source: {name}")
    return path


def production_files():
    def listed(repository, *args):
        output = subprocess.check_output(["git", "ls-files", "-z", *args], cwd=repository)
        return {name.decode("utf-8") for name in output.split(b"\0") if name}

    files = listed(ROOT, "--", "src/main/java", "src/main/resources",
                   "plugins/price-collectors", "scripts/os-schedule")
    # A new source module may be imported by a tracked one before it is staged.
    sources = ("plugins/price-collectors/", "scripts/os-schedule/")
    names = listed(ROOT, "--others", "--exclude-standard", "--", *sources, "src/main/java")
    files.update(name for name in names if (name.startswith(sources) and name.endswith(".py"))
                 or (name.startswith("src/main/java/") and name.endswith(".java")))
    external_untracked = {
        "workers/process-python": ("aiw_worker", "aiw_model"),
        "personal-secretary": ("secretary", "knowledge", "pet", "ui"),
    }
    for prefix, directories in external_untracked.items():
        repository = EXTERNAL_SOURCES[prefix]
        external = listed(repository)
        extra = listed(repository, "--others", "--exclude-standard", "--", *directories)
        files.update(f"{prefix}/{name}" for name in external | extra)
    return {name for name in files if source_path(name).exists()}


def runtime_files():
    yield "__main__.py", "src/main/python/__main__.py"
    for name in ADAPTERS:
        yield "platform_adapters/" + name, "src/main/python/platform_adapters/" + name
    for name in SHARED:
        yield "aiw_model/" + name, "src/main/python/aiw_model/" + name
    for name in PROFILES:
        yield "profiles/" + name, "src/main/resources/plane-runtime/profiles/" + name


def build_jar(directory, tracked, version, offline):
    # An empty staging tree prevents deleted classes and old Flyway scripts leaking from target/.
    inputs = {name for name in tracked if name.startswith(("src/main/java/", "src/main/resources/"))}
    inputs.add("pom.xml")
    inputs.update(path for _, path in runtime_files())
    for name in inputs:
        target = directory / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source(name), target)
    maven = shutil.which("mvn")
    if not maven:
        raise SystemExit("Maven not found. Set PATH to Maven and JAVA_HOME to JDK 25.")
    subprocess.run([maven, *(["-o"] if offline else []), "-Dmaven.test.skip=true", "package"],
                   cwd=directory, check=True)
    return directory / "target" / f"aiw-de-r10-{version}.jar"


def check_jar(jar):
    with ZipFile(jar) as archive:
        prefix = "BOOT-INF/classes/"
        names = set(archive.namelist())
        if not any(name.startswith("BOOT-INF/lib/spring-boot-") for name in names):
            raise SystemExit("Expected an executable Spring Boot JAR.")
        for name, path in runtime_files():
            entry = prefix + "plane-runtime/" + name
            if entry not in names or archive.read(entry) != source(path).read_bytes():
                raise SystemExit(f"JAR and model runtime differ: {name}")
        migrations = {name.removeprefix(prefix) for name in names
                      if name.startswith(prefix + "db/migration/") and name.endswith(".sql")}
        expected = {"db/migration/" + p.name for p in (ROOT / "src/main/resources/db/migration").glob("*.sql")}
        if migrations != expected or not expected:
            raise SystemExit("JAR migration list differs from the source tree.")


def component(name):
    path = Path(name)
    if any(p.startswith(".") or p in {"test", "tests", "build", "dist", "__pycache__"} for p in path.parts):
        return None
    if path.name.startswith("test_") or path.suffix.lower() not in {
        ".py", ".md", ".toml", ".txt", ".yaml", ".json", ".sha256", ".example", ".css", ".html",
        ".js", ".webp", ".ps1", ".sh", ""
    }:
        return None
    if name.startswith(("plugins/price-collectors/", "scripts/os-schedule/")):
        return "plane"
    if name.startswith(WORKER) and (path.parts[2] in {"aiw_model", "aiw_worker", "profiles", "scripts", "skills", "docs"}
            or name[len(WORKER):] in {"process_worker.py", "managed_worker.py", "worker.env.example",
                                      "requirements.txt", "R2-SKILL-INTEGRITY.sha256", "README.md"}):
        return "worker"
    if name.startswith("personal-secretary/") and (path.parts[1] in {"secretary", "knowledge", "skills", "scripts", "ui", "pet"}
            or path.name in {"main.py", "env_config.py", "package_entry.py", "requirements.txt",
                             "requirements-desktop.txt", "README.md"}):
        return "secretary"
    return None


def package(directory, jar, version, tracked):
    check_jar(jar)
    files = {"app.jar": ("plane", jar),
             "desktop.py": ("plane", source("scripts/desktop.py")),
             "plane-runtime/requirements.txt": ("plane", source("src/main/python/requirements.txt"))}
    for name in ("__init__.py", "desktop_browser.py", "desktop_launcher.py", "desktop_webview.py"):
        adapter = "platform_adapters/" + name
        files["plane-runtime/" + adapter] = ("plane", source("src/main/python/" + adapter))
    for name in ("aiwde.py", "install.ps1", "install.sh", "README.md"):
        files[name] = ("common", source("distribution/" + name))
    manuals = {
        "docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md": "docs/current-zh/DEPLOYMENT-AND-OPERATIONS.md",
        "docs/current-zh/AGENT-MTLS-DEPLOYMENT.md": "docs/current-zh/AGENT-MTLS-DEPLOYMENT.md",
        "docs/MODEL-AUTHENTICATION.md": "docs/MODEL-AUTHENTICATION.md",
        "docs/personal-secretary-knowledge-handoff.md": "personal-secretary/docs/personal-secretary-knowledge-handoff.md",
    }
    for target, name in manuals.items():
        files[target] = ("common", source(name))
    for name in tracked | {WORKER + "aiw_model/" + file for file in SHARED}:
        group = component(name)
        if group:
            files[name] = (group, source(name))
    required = {WORKER + "managed_worker.py", WORKER + "process_worker.py", WORKER + "skills/VERSION",
                WORKER + "requirements.txt", "personal-secretary/main.py", "personal-secretary/ui/index.html",
                "personal-secretary/requirements.txt", "personal-secretary/knowledge/client.py",
                "plugins/price-collectors/runner.py", "scripts/os-schedule/manage.py", "scripts/os-schedule/linux_at.py"}
    if missing := required - files.keys():
        raise SystemExit(f"Missing distribution files: {sorted(missing)}")
    base = "AIWDE-" + version
    manifest = {}
    target = directory / (base + ".zip")
    with ZipFile(target, "w", ZIP_DEFLATED) as archive:
        for name, (group, path) in sorted(files.items()):
            data = path.read_bytes()
            if name.endswith(".sh"):
                data = data.replace(b"\r\n", b"\n")
            manifest[name] = {"component": group, "sha256": hashlib.sha256(data).hexdigest()}
            archive.writestr(base + "/" + name, data)
        archive.writestr(base + "/manifest.json", json.dumps({"version": version, "files": manifest}, indent=2))
    destination = ROOT / "dist"
    destination.mkdir(exist_ok=True)
    output = destination / target.name
    digest = sha256(target)
    shutil.copyfile(target, output)
    output.with_suffix(".zip.sha256").write_text(f"{digest}  {output.name}\n", encoding="ascii")
    print(f"{output}\nSHA-256 {digest}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--offline", action="store_true", help="Use only locally cached Maven dependencies")
    parser.add_argument("--jar", type=Path, help="Reuse an executable JAR built from this checkout")
    args = parser.parse_args()
    version = ET.parse(ROOT / "pom.xml").getroot().findtext("{*}version")
    tracked = production_files()
    with tempfile.TemporaryDirectory(prefix="aiwde-release-") as temp:
        directory = Path(temp) / "aiwde"
        directory.mkdir()
        jar = args.jar or build_jar(directory, tracked, version, args.offline)
        package(directory, jar, version, tracked)


if __name__ == "__main__":
    main()
