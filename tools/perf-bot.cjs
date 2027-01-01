// Octant 真实服务端性能探针用 mineflayer 机器人。
// 需要 Node.js 与本机 mineflayer（默认在 .runtime-test/bot/node_modules，
// 可用 --module-dir 或 PERF_BOT_MODULE_DIR 指定）。本文件不随项目发布依赖。
//
// 用法：
//   node tools/perf-bot.cjs --port 56611 --version 1.21.11 --count 1 --prefix PerfBot
//   node tools/perf-bot.cjs --port 56812 --version 1.20.4 --count 100 --prefix PerfHold
// 就绪后每登录一台打印 BOT READY <name>，全部就绪打印 BOT ALL_READY <count>；
// 单台在 timeout 内未 spawn 会销毁重连（最多 3 次），避免代理握手偶发卡死拖垮整批。
// 标准输入收到 quit 或进程被终止时退出。
'use strict';

const fs = require('fs');
const path = require('path');

function arg(name, fallback) {
  const index = process.argv.indexOf('--' + name);
  if (index < 0 || index + 1 >= process.argv.length) {
    return fallback;
  }
  return process.argv[index + 1];
}

const host = arg('host', '127.0.0.1');
const port = Number(arg('port', '0'));
const version = arg('version', '1.21.11');
const count = Number(arg('count', '1'));
const prefix = arg('prefix', 'PerfBot');
const physics = arg('physics', 'true') !== 'false';
const moduleDir = arg('module-dir', process.env.PERF_BOT_MODULE_DIR
  || path.join(__dirname, '..', '.runtime-test', 'bot', 'node_modules'));
const timeoutSec = Number(arg('timeout', '300'));
const spawnTimeoutMs = Number(arg('spawn-timeout', '15')) * 1000;

if (!port || count < 1) {
  console.error('perf-bot: --port and --count are required');
  process.exit(2);
}
if (!fs.existsSync(path.join(moduleDir, 'mineflayer'))) {
  console.error('perf-bot: mineflayer not found under ' + moduleDir);
  process.exit(2);
}
module.paths.push(moduleDir);
const mineflayer = require('mineflayer');

const bots = new Map();
let ready = 0;
let quitting = false;

function log(line) {
  console.log('[' + new Date().toISOString().slice(11, 19) + '] ' + line);
}

function quitAll(code) {
  if (quitting) {
    return;
  }
  quitting = true;
  for (const bot of bots.values()) {
    try {
      bot.quit();
    } catch (ignored) {
      // 关闭阶段忽略单台机器人异常
    }
  }
  setTimeout(() => process.exit(code), 500);
}

function nameFor(index) {
  if (count === 1) {
    return prefix;
  }
  return prefix + String(index + 1).padStart(3, '0');
}

log('START host=' + host + ' port=' + port + ' version=' + version
  + ' count=' + count + ' physics=' + physics);

function connect(index, attempt) {
  if (quitting) {
    return;
  }
  const username = nameFor(index);
  const previous = bots.get(username);
  if (previous) {
    try {
      previous.removeAllListeners();
      previous.quit();
    } catch (ignored) {
      // 重连前清理旧连接
    }
  }
  const bot = mineflayer.createBot({
    host,
    port,
    username,
    version,
    auth: 'offline',
    physicsEnabled: physics,
  });
  bots.set(username, bot);
  let settled = false;
  let timer = null;

  function sanitizeAngle() {
    if (!bot.entity) {
      return;
    }
    if (!Number.isFinite(bot.entity.yaw)) {
      bot.entity.yaw = 0;
    }
    if (!Number.isFinite(bot.entity.pitch)) {
      bot.entity.pitch = 0;
    }
  }

  function retryOrGiveUp(reason) {
    if (settled || quitting) {
      return;
    }
    settled = true;
    if (timer) {
      clearTimeout(timer);
      timer = null;
    }
    if (attempt < 3) {
      log('BOT RETRY ' + username + ' attempt=' + (attempt + 1) + ' reason=' + reason);
      setTimeout(() => connect(index, attempt + 1), 1200);
    } else {
      log('BOT FAILED ' + username + ' reason=' + reason);
    }
  }

  timer = setTimeout(() => {
    try {
      bot.quit();
    } catch (ignored) {
      // 超时主动断开
    }
    retryOrGiveUp('spawn-timeout');
  }, spawnTimeoutMs);

  bot.on('physicsTick', sanitizeAngle);
  bot.once('spawn', () => {
    if (settled || quitting) {
      return;
    }
    settled = true;
    if (timer) {
      clearTimeout(timer);
      timer = null;
    }
    sanitizeAngle();
    ready++;
    log('BOT READY ' + username + ' ' + ready + '/' + count);
    if (ready === count) {
      log('BOT ALL_READY ' + count);
    }
  });
  bot.on('kicked', (reason) => {
    let shown = '';
    try {
      shown = JSON.stringify(reason);
    } catch (ignored) {
      shown = String(reason);
    }
    if (settled) {
      console.log('BOT KICKED ' + username + ' ' + shown);
    } else {
      retryOrGiveUp('kicked:' + shown);
    }
  });
  bot.on('error', (error) => {
    const shown = String(error && error.message ? error.message : error).replace(/\s+/g, ' ');
    if (!settled) {
      retryOrGiveUp('error:' + shown);
    } else if (!quitting) {
      console.log('BOT ERROR ' + username + ' ' + shown);
    }
  });
  bot.on('end', (reason) => {
    if (!settled) {
      retryOrGiveUp('end:' + String(reason || ''));
    } else if (!quitting) {
      console.log('BOT END ' + username + ' ' + String(reason || ''));
    }
  });
}

for (let index = 0; index < count; index++) {
  connect(index, 0);
}

process.stdin.setEncoding('utf8');
process.stdin.on('data', (chunk) => {
  if (String(chunk).trim() === 'quit') {
    quitAll(0);
  }
});
process.stdin.on('end', () => quitAll(0));
process.on('SIGTERM', () => quitAll(0));
process.on('SIGINT', () => quitAll(0));
setTimeout(() => {
  log('BOT TIMEOUT');
  quitAll(1);
}, Math.max(1, timeoutSec) * 1000);
