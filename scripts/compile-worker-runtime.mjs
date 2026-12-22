// Compile production sources only. No tests, SDK execution, model calls or retained distribution.
import { stripTypeScriptTypes } from "node:module";
import { readdir, readFile, mkdtemp, rm, rmdir } from "node:fs/promises";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import os from "node:os";
import path from "node:path";

const root = fileURLToPath(new URL("../", import.meta.url));
let failed = false;
for (const worker of ["process-typescript"]) {
  const directory = path.join(root, "workers", worker, "src");
  for (const file of (await readdir(directory)).filter(file => file.endsWith(".ts") && !file.endsWith(".test.ts"))) {
    try {
      stripTypeScriptTypes(await readFile(path.join(directory, file), "utf8"), { mode: "transform", sourceUrl: file });
    } catch (error) {
      failed = true;
      console.error(`${worker}/${file}: ${error.message}`);
    }
  }
}
function compile(executable, args, cwd = root, env = process.env) {
  const result = spawnSync(executable, args, { cwd, env, windowsHide: true, encoding: "utf8", maxBuffer: 1024 * 1024, timeout: 120000 });
  if (result.error || result.status !== 0) { failed = true; console.error(result.error?.message ?? result.stderr ?? "compile failed"); }
  return result;
}
for (const directory of [path.join(root, "workers/process-typescript/runtime-core"), path.join(root, "extern-workers/process-typescript/scripts")]) {
  for (const file of (await readdir(directory)).filter(file => file.endsWith(".mjs"))) compile(process.execPath, ["--check", path.join(directory, file)]);
}
const uiModules = path.join(root, "src/main/resources/static/ui/modules");
for (const module of await readdir(uiModules, { withFileTypes: true })) {
  if (!module.isDirectory()) continue;
  const directory = path.join(uiModules, module.name);
  for (const file of (await readdir(directory)).filter(file => file.endsWith(".js"))) {
    compile(process.execPath, ["--check", path.join(directory, file)]);
  }
}
const pyDirectory = path.resolve(root, "../employ");
const pythonFiles = (await readdir(pyDirectory)).filter(file => file.endsWith(".py") && !file.startsWith("test_"))
  .map(file => path.join(pyDirectory, file));
for (const pythonPackage of [path.join(pyDirectory, "aiw_worker"), path.join(pyDirectory, "aiw_model"),
                             path.join(root, "src/main/python")]) {
  for (const file of await readdir(pythonPackage, { recursive: true })) {
    if (file.endsWith(".py")) pythonFiles.push(path.join(pythonPackage, file));
  }
}
compile("python", ["-c", "import sys,pathlib; [compile(pathlib.Path(p).read_text(encoding='utf-8-sig'),p,'exec') for p in sys.argv[1:]]", ...pythonFiles], root, { ...process.env, PYTHONDONTWRITEBYTECODE: "1" });
const temporary = await mkdtemp(path.join(os.tmpdir(), "aiw-worker-compile-"));
const artifacts = [];
try {
  for (const worker of ["process-go"]) {
    const artifact = path.resolve(temporary, worker + (process.platform === "win32" ? ".exe" : ""));
    artifacts.push(artifact);
    // Compile-only has no release provenance claim; avoid Git stamping in isolated worktrees.
    compile("go", ["build", "-buildvcs=false", "-o", artifact, "."], path.join(root, "workers", worker), { ...process.env, GOPROXY: "off", GOSUMDB: "off", GOTOOLCHAIN: "local" });
  }
} finally {
  for (const artifact of artifacts) {
    if (path.dirname(artifact) !== path.resolve(temporary)) throw new Error("compile artifact path escaped temporary directory");
    await rm(artifact, { force: true });
  }
  await rmdir(temporary);
}
if (failed) process.exitCode = 1;
else console.log("Worker compile-only passed: TypeScript syntax, JavaScript syntax, Python syntax, Go compiler. No type check, tests, model/network calls or retained distribution.");
