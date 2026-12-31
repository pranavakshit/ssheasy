import type {
  ContainerInfo,
  CpuSnapshot,
  DiskMount,
  GpuStat,
  ListeningPort,
  MemorySnapshot,
  MonitorSnapshot,
  NetInterfaceStat,
  ProcessInfo,
  SecurityPosture,
  SystemdUnit,
} from './types';

export const SEC_MARK = '===EASYSSH_SEP===';

export function shellQuote(input: string): string {
  if (input.includes('\0')) {
    throw new Error('Invalid input: contains NUL byte.');
  }
  return `'${input.replace(/'/g, `'\\''`)}'`;
}

export function validateContainerId(id: string): string {
  if (!/^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$/.test(id)) {
    throw new Error(`Invalid container identifier: ${id}`);
  }
  return id;
}

export function validateSystemdUnit(unit: string): string {
  if (!/^[A-Za-z0-9:_@.-]{1,128}$/.test(unit) || unit.startsWith('-')) {
    throw new Error(`Invalid systemd unit name: ${unit}`);
  }
  return unit;
}

export function validatePid(pid: number): number {
  if (!Number.isInteger(pid) || pid <= 1) {
    throw new Error(`Refusing invalid PID: ${pid}`);
  }
  return pid;
}

export function opsCmd(useSudo: boolean, args: string[]): string {
  const parts: string[] = [];
  if (useSudo) {
    parts.push('sudo', '-n');
  }
  for (const a of args) {
    parts.push(shellQuote(a));
  }
  return parts.join(' ');
}

export function buildMonitorScript(): string {
  return (
    `grep PRETTY_NAME /etc/os-release 2>/dev/null | head -n1 | cut -d= -f2- | tr -d '"'; ` +
    `echo '${SEC_MARK}'; uname -r; ` +
    `echo '${SEC_MARK}'; uptime -p 2>/dev/null || uptime; ` +
    `echo '${SEC_MARK}'; who 2>/dev/null | wc -l; ` +
    `echo '${SEC_MARK}'; cat /proc/stat; ` +
    `echo '${SEC_MARK}'; cat /proc/loadavg; ` +
    `echo '${SEC_MARK}'; cat /proc/meminfo; ` +
    `echo '${SEC_MARK}'; df -B1 -P 2>/dev/null; ` +
    `echo '${SEC_MARK}'; cat /proc/net/dev; ` +
    `echo '${SEC_MARK}'; (ss -tulpn 2>/dev/null || netstat -tulpn 2>/dev/null); ` +
    `echo '${SEC_MARK}'; (command -v nvidia-smi >/dev/null 2>&1 && nvidia-smi --query-gpu=name,utilization.gpu,memory.used,memory.total,temperature.gpu,power.draw --format=csv,noheader,nounits 2>/dev/null || true); ` +
    `echo '${SEC_MARK}'; uname -m 2>/dev/null || true; ` +
    `echo '${SEC_MARK}'; who 2>/dev/null | awk '{print $1 " (" $2 ")"}' | paste -sd ', ' - || true`
  );
}

export function buildSecurityPostureScript(): string {
  return (
    `echo "PERMIT_ROOT=$(grep -iE '^\\s*PermitRootLogin\\s+' /etc/ssh/sshd_config /etc/ssh/sshd_config.d/* 2>/dev/null | tail -n1 | awk '{print $2}')"; ` +
    `echo "PASS_AUTH=$(grep -iE '^\\s*PasswordAuthentication\\s+' /etc/ssh/sshd_config /etc/ssh/sshd_config.d/* 2>/dev/null | tail -n1 | awk '{print $2}')"; ` +
    `echo "UFW=$( (ufw status 2>/dev/null | head -n1) || echo 'unavailable')"; ` +
    `echo "FAIL2BAN=$( (systemctl is-active fail2ban 2>/dev/null) || echo 'inactive')"; ` +
    `echo "UPDATES=$( (apt list --upgradable 2>/dev/null | tail -n +2 | grep -ci security) || echo 0)"; ` +
    `echo "FAILED_LOGINS=$( (grep -c 'Failed password' /var/log/auth.log 2>/dev/null) || echo 0)"`
  );
}

export function buildXrdpStatusScript(): string {
  return (
    `echo "INSTALLED=$(command -v xrdp >/dev/null 2>&1 && echo yes || echo no)"; ` +
    `echo "ACTIVE=$(systemctl is-active xrdp 2>/dev/null || echo inactive)"; ` +
    `echo "DESKTOP=$(ls /usr/share/xsessions 2>/dev/null | head -n 5 | tr '\\n' ' ')"`
  );
}

export const XRDP_INSTALL_PTY_SCRIPT = [
  'if command -v apt-get >/dev/null 2>&1; then',
  '  sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y xrdp xfce4 xfce4-goodies dbus-x11',
  'elif command -v dnf >/dev/null 2>&1; then',
  '  sudo dnf install -y epel-release || true; sudo dnf install -y xrdp xfce4-session xfce4-panel xfdesktop xfwm4 xfce4-terminal dbus-x11',
  'elif command -v yum >/dev/null 2>&1; then',
  '  sudo yum install -y epel-release || true; sudo yum install -y xrdp xfce4-session xfce4-panel xfdesktop xfwm4 xfce4-terminal dbus-x11',
  'elif command -v pacman >/dev/null 2>&1; then',
  '  sudo pacman -Sy --noconfirm xrdp xfce4 xfce4-goodies xorg-server dbus',
  'else',
  '  echo "Unsupported package manager — install xrdp and xfce4 manually."',
  'fi',
  'if getent group ssl-cert >/dev/null 2>&1; then sudo adduser xrdp ssl-cert || true; fi',
  'echo "xfce4-session" > ~/.xsession',
  'if [ -f /etc/xrdp/startwm.sh ]; then sudo sed -i "s/^test -x \\/etc\\/X11\\/Xsession/# test -x \\/etc\\/X11\\/Xsession/" /etc/xrdp/startwm.sh || true; fi',
  'sudo systemctl enable --now xrdp && systemctl status xrdp --no-pager | head -n 10',
].join('\n');

export interface MonitorDeltaState {
  prevCpu: Map<string, [number, number]>;
  prevNet: Map<string, [number, number]>;
  lastNetTs: number;
}

export function parseMonitorSnapshot(
  raw: string,
  state: MonitorDeltaState,
): MonitorSnapshot {
  const parts = raw.split(SEC_MARK).map((s) => s.trim());
  const get = (i: number) => parts[i] ?? '';

  const currCpu = parseProcStat(get(4));
  const cpu = computeCpu(state.prevCpu, currCpu, get(5));
  state.prevCpu = currCpu;

  const memory = parseMeminfo(get(6));
  const disks = parseDfPosix(get(7));

  const now = performance.now();
  const elapsed = state.lastNetTs > 0 ? Math.max((now - state.lastNetTs) / 1000, 0.05) : 1;
  const { net, currNet } = parseProcNetDev(get(8), state.prevNet, elapsed);
  state.prevNet = currNet;
  state.lastNetTs = now;

  return {
    osName: get(0),
    kernel: get(1),
    uptime: get(2),
    users: parseInt(get(3), 10) || 0,
    cpu,
    memory,
    disks,
    net,
    listeningPorts: parseSsTulpn(get(9)),
    gpus: parseNvidiaSmi(get(10)),
    arch: get(11),
    loggedUsersDetail: get(12),
  };
}

function parseProcStat(raw: string): Map<string, [number, number]> {
  const map = new Map<string, [number, number]>();
  for (const line of raw.split(/\r?\n/)) {
    if (!line.startsWith('cpu')) continue;
    const parts = line.trim().split(/\s+/);
    if (parts.length < 5) continue;
    const vals = parts.slice(1).map((v) => Number(v)).filter((n) => Number.isFinite(n));
    if (vals.length < 4) continue;
    const idle = vals[3] + (vals[4] ?? 0);
    const total = vals.reduce((a, b) => a + b, 0);
    map.set(parts[0], [idle, total]);
  }
  return map;
}

function computeCpu(
  prev: Map<string, [number, number]>,
  curr: Map<string, [number, number]>,
  loadavg: string,
): CpuSnapshot {
  const calc = (key: string) => {
    const p = prev.get(key);
    const c = curr.get(key);
    if (!p || !c || c[1] <= p[1]) return 0;
    const dt = c[1] - p[1];
    const di = Math.max(0, c[0] - p[0]);
    return Math.min(100, Math.max(0, ((dt - di) / dt) * 100));
  };
  const coreKeys = [...curr.keys()]
    .filter((k) => k.length > 3 && k.startsWith('cpu'))
    .sort((a, b) => (parseInt(a.slice(3), 10) || 0) - (parseInt(b.slice(3), 10) || 0));
  const loads = loadavg.trim().split(/\s+/).slice(0, 3).map((s) => Number(s) || 0);
  return {
    totalPercent: calc('cpu'),
    perCorePercent: coreKeys.map(calc),
    load1m: loads[0] ?? 0,
    load5m: loads[1] ?? 0,
    load15m: loads[2] ?? 0,
  };
}

function parseMeminfo(raw: string): MemorySnapshot {
  const kv = new Map<string, number>();
  for (const line of raw.split(/\r?\n/)) {
    const idx = line.indexOf(':');
    if (idx < 0) continue;
    const k = line.slice(0, idx).trim();
    const kb = parseInt(line.slice(idx + 1).trim().split(/\s+/)[0] ?? '', 10);
    if (Number.isFinite(kb)) kv.set(k, kb * 1024);
  }
  const total = kv.get('MemTotal') ?? 0;
  const avail = kv.get('MemAvailable') ?? kv.get('MemFree') ?? 0;
  const swapTotal = kv.get('SwapTotal') ?? 0;
  const swapFree = kv.get('SwapFree') ?? 0;
  return {
    totalBytes: total,
    usedBytes: Math.max(0, total - avail),
    cachedBytes: kv.get('Cached') ?? 0,
    buffersBytes: kv.get('Buffers') ?? 0,
    availableBytes: avail,
    swapTotalBytes: swapTotal,
    swapUsedBytes: Math.max(0, swapTotal - swapFree),
  };
}

function parseDfPosix(raw: string): DiskMount[] {
  const out: DiskMount[] = [];
  for (const line of raw.split(/\r?\n/).slice(1)) {
    const p = line.trim().split(/\s+/);
    if (p.length < 6) continue;
    if (['tmpfs', 'devtmpfs', 'overlay', 'squashfs'].includes(p[0])) continue;
    const total = Number(p[1]);
    const used = Number(p[2]);
    const avail = Number(p[3]);
    if (!Number.isFinite(total) || !Number.isFinite(used) || !Number.isFinite(avail)) continue;
    out.push({
      filesystem: p[0],
      mountPoint: p[5],
      totalBytes: total,
      usedBytes: used,
      availBytes: avail,
      percent: parseFloat(p[4].replace('%', '')) || 0,
    });
  }
  return out;
}

function parseProcNetDev(
  raw: string,
  prev: Map<string, [number, number]>,
  elapsed: number,
): { net: NetInterfaceStat[]; currNet: Map<string, [number, number]> } {
  const currNet = new Map<string, [number, number]>();
  const net: NetInterfaceStat[] = [];
  for (const line of raw.split(/\r?\n/).slice(2)) {
    const idx = line.indexOf(':');
    if (idx < 0) continue;
    const name = line.slice(0, idx).trim();
    if (!name || name === 'lo') continue;
    const cols = line.slice(idx + 1).trim().split(/\s+/).map((v) => Number(v) || 0);
    if (cols.length < 9) continue;
    const rx = cols[0];
    const tx = cols[8];
    currNet.set(name, [rx, tx]);
    const p = prev.get(name);
    net.push({
      name,
      rxBytes: rx,
      txBytes: tx,
      rxBytesPerSec: p ? Math.max(0, rx - p[0]) / elapsed : 0,
      txBytesPerSec: p ? Math.max(0, tx - p[1]) / elapsed : 0,
    });
  }
  return { net, currNet };
}

function parseSsTulpn(raw: string): ListeningPort[] {
  const out: ListeningPort[] = [];
  const seen = new Set<string>();
  for (const line of raw.split(/\r?\n/).slice(1)) {
    const cols = line.trim().split(/\s+/);
    if (cols.length < 5) continue;
    const proto = cols[0].toUpperCase();
    const lastColon = cols[4].lastIndexOf(':');
    if (lastColon < 0) continue;
    const localAddr = cols[4].slice(0, lastColon);
    const port = parseInt(cols[4].slice(lastColon + 1), 10);
    if (!Number.isFinite(port)) continue;
    const key = `${proto}|${localAddr}|${port}`;
    if (seen.has(key)) continue;
    seen.add(key);
    const procRaw = cols[6] ?? '';
    const process = procRaw.split('"')[1] ?? '';
    out.push({ proto, localAddr, port, process });
  }
  return out.sort((a, b) => a.port - b.port || a.proto.localeCompare(b.proto));
}

function parseNvidiaSmi(raw: string): GpuStat[] {
  const out: GpuStat[] = [];
  for (const line of raw.split(/\r?\n/)) {
    const cols = line.split(',').map((s) => s.trim());
    if (cols.length < 6) continue;
    out.push({
      name: cols[0],
      utilizationPercent: parseFloat(cols[1]) || 0,
      vramUsedMb: parseInt(cols[2], 10) || 0,
      vramTotalMb: parseInt(cols[3], 10) || 0,
      tempC: parseInt(cols[4], 10) || 0,
      powerWatts: parseFloat(cols[5]) || 0,
    });
  }
  return out;
}

export function parsePsAux(raw: string): ProcessInfo[] {
  const out: ProcessInfo[] = [];
  for (const line of raw.split(/\r?\n/).slice(1)) {
    const cols = line.trim().split(/\s+/);
    if (cols.length < 11) continue;
    const pid = parseInt(cols[1], 10);
    if (!Number.isFinite(pid)) continue;
    out.push({
      pid,
      user: cols[0],
      cpuPercent: parseFloat(cols[2]) || 0,
      memPercent: parseFloat(cols[3]) || 0,
      command: cols.slice(10).join(' '),
    });
  }
  return out;
}

export function parseSystemctlUnits(raw: string): SystemdUnit[] {
  const out: SystemdUnit[] = [];
  for (const line of raw.split(/\r?\n/)) {
    const cleaned = line.trim().replace(/^●/, '').trim();
    const cols = cleaned.split(/\s+/);
    if (cols.length < 4 || !cols[0].endsWith('.service')) continue;
    out.push({
      unit: cols[0],
      loadState: cols[1],
      activeState: cols[2],
      subState: cols[3],
      description: cols.slice(4).join(' '),
    });
  }
  return out;
}

export function parseSecurityPosture(raw: string): SecurityPosture {
  const p: SecurityPosture = {
    permitRootLogin: 'unknown',
    passwordAuthentication: 'unknown',
    ufwStatus: 'unknown',
    fail2banStatus: 'unknown',
    pendingUpdates: 0,
    recentFailedLogins: 0,
  };
  for (const line of raw.split(/\r?\n/)) {
    const idx = line.indexOf('=');
    if (idx < 0) continue;
    const k = line.slice(0, idx).trim();
    const v = line.slice(idx + 1).trim();
    if (k === 'PERMIT_ROOT' && v) p.permitRootLogin = v;
    else if (k === 'PASS_AUTH' && v) p.passwordAuthentication = v;
    else if (k === 'UFW' && v) p.ufwStatus = v;
    else if (k === 'FAIL2BAN' && v) p.fail2banStatus = v;
    else if (k === 'UPDATES') p.pendingUpdates = parseInt(v, 10) || 0;
    else if (k === 'FAILED_LOGINS') p.recentFailedLogins = parseInt(v, 10) || 0;
  }
  return p;
}

export function parseDockerPsJson(raw: string): ContainerInfo[] {
  const out: ContainerInfo[] = [];
  for (const line of raw.split(/\r?\n/)) {
    const trimmed = line.trim();
    if (!trimmed) continue;
    try {
      const v = JSON.parse(trimmed) as Record<string, string>;
      if (!v.ID) continue;
      const labels = v.Labels ?? '';
      const proj = labels
        .split(',')
        .find((kv) => kv.startsWith('com.docker.compose.project='))
        ?.slice('com.docker.compose.project='.length);
      out.push({
        id: v.ID,
        name: (v.Names ?? '').replace(/^\//, ''),
        image: v.Image ?? '',
        state: (v.State ?? '').toLowerCase(),
        status: v.Status ?? '',
        ports: v.Ports ?? '',
        composeProject: proj || null,
        cpuPercent: null,
        memUsage: null,
      });
    } catch {
      // skip non-JSON warning lines
    }
  }
  return out;
}

export function mergeDockerStats(containers: ContainerInfo[], statsRaw: string) {
  const byId = new Map<string, [string, string]>();
  for (const line of statsRaw.split(/\r?\n/)) {
    const trimmed = line.trim();
    if (!trimmed) continue;
    try {
      const v = JSON.parse(trimmed) as Record<string, string>;
      if (v.ID) {
        byId.set(v.ID.slice(0, 12), [v.CPUPerc ?? '0.00%', v.MemUsage ?? '']);
      }
    } catch {
      // skip malformed lines
    }
  }
  for (const c of containers) {
    const hit = byId.get(c.id.slice(0, 12));
    if (hit) {
      c.cpuPercent = hit[0];
      c.memUsage = hit[1];
    }
  }
}
