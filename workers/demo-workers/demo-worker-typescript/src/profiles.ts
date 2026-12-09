import { existsSync, readdirSync, readFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import * as toml from "@iarna/toml";

export interface TaskProfile {
  name: string;
  capability: string;
  allowedTaskTypes: string[];
  resultKind: "REPORT" | "VERDICT" | "DELIVERY";
  readOnly: boolean;
  instruction: string;
  protocolSkills: string[];
  primarySkill: string;
}

const fields = ["name", "capability", "allowedTaskTypes", "resultKind", "readOnly", "instruction", "protocolSkills", "primarySkill"];
const moduleDirectory = path.dirname(fileURLToPath(import.meta.url));
const profileDirectory = path.resolve(process.env.AIW_PROCESS_PROFILES_ROOT || (
  existsSync(path.join(moduleDirectory, "profiles"))
    ? path.join(moduleDirectory, "profiles")
    : path.join(moduleDirectory, "../profiles")
));

export function loadProfile(file: string): TaskProfile {
  if (path.extname(file) !== ".toml") throw new Error(`profile must be a .toml file: ${file}`);
  const value = toml.parse(readFileSync(file, "utf8")) as Record<string, unknown>;
  const actual = Object.keys(value).sort();
  if (actual.join("|") !== [...fields].sort().join("|")) throw new Error(`invalid profile ${file}: fields=${actual.join(",")}`);
  for (const key of ["name", "capability", "instruction", "primarySkill"]) {
    if (typeof value[key] !== "string" || !(value[key] as string).trim()) throw new Error(`invalid profile ${file}: ${key} must be a nonempty string`);
  }
  for (const key of ["allowedTaskTypes", "protocolSkills"]) {
    const items = value[key];
    if (!Array.isArray(items) || items.length === 0 || items.some(x => typeof x !== "string" || !x.trim())) {
      throw new Error(`invalid profile ${file}: ${key} must be a nonempty string array`);
    }
  }
  if (value.allowedTaskTypes instanceof Array && (value.allowedTaskTypes.length !== 1 || value.allowedTaskTypes[0] !== "EXTERNAL_WORK")) {
    throw new Error(`invalid profile ${file}: allowedTaskTypes must be [EXTERNAL_WORK]`);
  }
  if (!["REPORT", "VERDICT", "DELIVERY"].includes(String(value.resultKind))) {
    throw new Error(`invalid profile ${file}: resultKind must be REPORT, VERDICT or DELIVERY`);
  }
  if ((value.resultKind === "DELIVERY") !== (value.readOnly === false)) {
    throw new Error(`invalid profile ${file}: resultKind conflicts with readOnly`);
  }
  if (typeof value.readOnly !== "boolean") throw new Error(`invalid profile ${file}: readOnly must be a boolean`);
  return value as unknown as TaskProfile;
}

export function loadTaskProfiles(): TaskProfile[] {
  const profiles = readdirSync(profileDirectory, { withFileTypes: true })
    .filter(file => file.isFile() && file.name.endsWith(".toml"))
    .map(file => loadProfile(path.join(profileDirectory, file.name)))
    .filter(profile => !["release-readiness", "development-orchestration"].includes(profile.capability));
  if (!profiles.length) throw new Error("TASK_PROFILES_REQUIRED");
  if (new Set(profiles.map(profile => profile.capability)).size !== profiles.length) {
    throw new Error("DUPLICATE_TASK_CAPABILITY");
  }
  return profiles;
}

export function assertAdditionalCapabilities(capabilities: Iterable<string>, profiles: readonly TaskProfile[]): void {
  const taskCapabilities = new Set(profiles.map(profile => profile.capability));
  for (const capability of capabilities) {
    if (capability === "*" || capability === "delegated-decision" || capability === "flexible-work-v1" || capability.startsWith("repo:")
        || ["release-readiness", "development-orchestration"].includes(capability) || taskCapabilities.has(capability)) {
      throw new Error("TASK_CAPABILITY_DENIED");
    }
  }
}
