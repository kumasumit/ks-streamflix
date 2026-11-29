// Known vulnerabilities in what KS StreamFlix ships (.github/workflows/dependency-watch.yml):
// the Maven libraries listed by Gradle's `dependencies` task, asked of OSV, and the bundled
// FFmpeg's version, asked of NVD. Only names and versions are sent.
//
//   node scripts/dependency-watch.mjs <dependencies.txt>            ask, and fail on any finding
//   node scripts/dependency-watch.mjs <dependencies.txt> --list     only print what would be asked
import { readFileSync } from "node:fs";

const [file, flag] = process.argv.slice(2);
if (!file) throw new Error("usage: dependency-watch.mjs <dependencies.txt> [--list]");

/** `group:artifact` and the version Gradle chose, from the lines of a dependency tree. */
export function libraries(tree) {
  const found = new Map();
  for (const line of tree.split("\n")) {
    const entry = line.match(/[+\\]--- (.+?)(?: \([*cn]\))?\s*$/)?.[1];
    if (!entry || entry.startsWith("project ")) continue;
    const [asked, chosen] = entry.split(" -> ");
    if (chosen?.startsWith("project ")) continue;
    // After "->" comes the chosen version, or another library altogether.
    const other = chosen?.split(":").length === 3 ? chosen.split(":") : null;
    const [group, name, declared] = other ?? asked.split(":");
    const version = other ? declared : (chosen ?? declared?.match(/\{strictly ([^}]+)\}/)?.[1] ?? declared);
    if (!name || !version || /[\s{}]/.test(version)) continue;
    found.set(`${group}:${name}@${version}`, { name: `${group}:${name}`, version });
  }
  return [...found.values()];
}

const ffmpeg = readFileSync(new URL("../gradle/bundled-ffmpeg.gradle.kts", import.meta.url), "utf8")
  .match(/val ffmpegVersion = "([0-9.]+)"/)?.[1];
if (!ffmpeg) throw new Error("The bundled FFmpeg's version was not found");
const shipped = libraries(readFileSync(file, "utf8"));
if (shipped.length < 20) throw new Error(`Only ${shipped.length} libraries read: the list is not what was expected`);

if (flag === "--list") {
  for (const l of shipped) console.log(`${l.name} ${l.version}`);
  console.log(`${shipped.length} libraries; FFmpeg ${ffmpeg}`);
  process.exit(0);
}

async function json(url, options) {
  const response = await fetch(url, { ...options, signal: AbortSignal.timeout(60_000) });
  if (!response.ok) throw new Error(`${new URL(url).host} answered ${response.status}`);
  return response.json();
}

const findings = [];
for (let i = 0; i < shipped.length; i += 500) {
  const batch = shipped.slice(i, i + 500);
  const answer = await json("https://api.osv.dev/v1/querybatch", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ queries: batch.map((l) => ({ package: { ecosystem: "Maven", name: l.name }, version: l.version })) }),
  });
  if (answer.results?.length !== batch.length) throw new Error("OSV's answer does not match the question");
  answer.results.forEach((result, n) => {
    for (const v of result.vulns ?? []) findings.push(`${batch[n].name} ${batch[n].version}: ${v.id}`);
  });
}

const nvd = await json(`https://services.nvd.nist.gov/rest/json/cves/2.0?virtualMatchString=cpe:2.3:a:ffmpeg:ffmpeg:${ffmpeg}`);
if (!Number.isInteger(nvd.totalResults) || !Array.isArray(nvd.vulnerabilities)) throw new Error("NVD's answer was not understood");
for (const v of nvd.vulnerabilities) findings.push(`FFmpeg ${ffmpeg}: ${v.cve.id}`);

console.log(`Checked ${shipped.length} libraries and FFmpeg ${ffmpeg}.`);
if (findings.length) {
  console.log(findings.join("\n"));
  process.exit(1);
}
console.log("Nothing known.");
