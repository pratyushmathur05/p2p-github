import { execFileSync, execSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const desktopDir = path.resolve(__dirname, '..');
const repoRoot = path.resolve(desktopDir, '..');
const stageDir = path.join(desktopDir, 'resources-stage');

const p2pDir = path.join(repoRoot, 'p2p-node');
const backendDir = path.join(repoRoot, 'backend');
const frontendDir = path.join(repoRoot, 'frontend');

const isWin = process.platform === 'win32';
const p2pBinaryName = isWin ? 'p2p-node.exe' : 'p2p-node';
const javaBinaryName = isWin ? 'java.exe' : 'java';
const jlinkBinaryName = isWin ? 'jlink.exe' : 'jlink';

const JLINK_MODULES = [
  'java.base',
  'java.compiler',
  'java.desktop',
  'java.instrument',
  'java.logging',
  'java.management',
  'java.naming',
  'java.net.http',
  'java.rmi',
  'java.scripting',
  'java.security.jgss',
  'java.security.sasl',
  'java.sql',
  'java.transaction.xa',
  'java.xml',
  'jdk.crypto.ec',
  'jdk.management',
  'jdk.unsupported',
  'jdk.zipfs',
].join(',');

function run(cmd, args, cwd, extraEnv = {}, useShell = false) {
  console.log(`> (${path.basename(cwd)}) ${cmd} ${args.join(' ')}`);
  execFileSync(cmd, args, {
    cwd,
    stdio: 'inherit',
    shell: useShell,
    env: { ...process.env, ...extraEnv },
  });
}

function resolveGoBinary() {
  if (isWin && process.env.LOCALAPPDATA) {
    const candidate = path.join(process.env.LOCALAPPDATA, 'Programs', 'Go', 'bin', 'go.exe');
    if (fs.existsSync(candidate)) {
      return candidate;
    }
  }
  return 'go';
}

function resolveJlinkBinary() {
  const javaHome = process.env.JAVA_HOME?.trim();
  if (javaHome) {
    const candidate = path.join(javaHome, 'bin', jlinkBinaryName);
    if (fs.existsSync(candidate)) {
      return candidate;
    }
  }
  return jlinkBinaryName;
}

fs.rmSync(stageDir, { recursive: true, force: true });
fs.mkdirSync(stageDir, { recursive: true });

// 1. Build Go p2p-node binary (shell: false preserves spaces in paths)
const goBin = resolveGoBinary();
const stagedP2p = path.join(stageDir, p2pBinaryName);
run(goBin, ['build', '-o', stagedP2p, './cmd/node'], p2pDir, {}, false);

// 2. Build Spring Boot backend JAR
const mavenOpts = process.env.MAVEN_OPTS || '-Xmx256m';
run('mvn', ['-DskipTests', 'package'], backendDir, { MAVEN_OPTS: mavenOpts }, isWin);
const builtJar = path.join(backendDir, 'target', 'peerforge-backend-0.1.0-SNAPSHOT.jar');
const stagedJar = path.join(stageDir, 'peerforge-backend.jar');
if (!fs.existsSync(builtJar)) {
  throw new Error(`Expected backend JAR not found at ${builtJar}`);
}
fs.copyFileSync(builtJar, stagedJar);

// 3. Build React frontend & copy dist/
if (!fs.existsSync(path.join(frontendDir, 'node_modules'))) {
  run('npm', ['install'], frontendDir, {}, isWin);
}
run('npm', ['run', 'build'], frontendDir, {}, isWin);
const frontendDist = path.join(frontendDir, 'dist');
const stagedFrontend = path.join(stageDir, 'frontend-dist');
if (!fs.existsSync(frontendDist)) {
  throw new Error(`Expected frontend dist not found at ${frontendDist}`);
}
fs.cpSync(frontendDist, stagedFrontend, { recursive: true });

// 4. Build minimal jlink JRE
const jlinkBin = resolveJlinkBinary();
const stagedJre = path.join(stageDir, 'jre');
run(
  jlinkBin,
  [
    '--add-modules',
    JLINK_MODULES,
    '--strip-debug',
    '--no-man-pages',
    '--no-header-files',
    '--compress=2',
    '--output',
    stagedJre,
  ],
  desktopDir,
  {},
  false
);
const stagedJava = path.join(stagedJre, 'bin', javaBinaryName);
if (!fs.existsSync(stagedJava)) {
  throw new Error(`Expected jlink java binary not found at ${stagedJava}`);
}
run(stagedJava, ['-version'], desktopDir, {}, false);

console.log(`Staged desktop resources successfully in ${stageDir}`);
