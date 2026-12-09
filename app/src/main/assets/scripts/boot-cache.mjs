// 太墟 Node 启动期路径查找缓存 shim（净室移植自 dsh-Go runtime/boot/boot-cache.mjs）
// 用法：NODE_OPTIONS="--import=/opt/taixu/scripts/boot-cache.mjs" node ...
//
// 在 PRoot 下每次 path stat / realpath / package.json 读取都会陷入 ptrace；
// 启动阶段（默认前 8000ms）模块解析会重复探测只读依赖树成千上万次。
// 本脚本仅在启动窗口内针对只读前缀（/usr/lib、/usr/local/lib、/opt/taixu 及 node_modules）
// 缓存 lstatSync / realpathSync / existsSync 结果，窗口期结束立刻恢复原生 node:fs 并清空缓存。

import fs from 'node:fs';
import path from 'node:path';

const READONLY_PREFIXES = ['/usr/lib/', '/usr/local/lib/', '/opt/taixu/'];
const windowMsRaw = Number(process.env.TAIXU_BOOT_CACHE_WINDOW_MS || 8000);
const WINDOW_MS = Number.isFinite(windowMsRaw) && windowMsRaw >= 500 ? Math.min(windowMsRaw, 30000) : 8000;

function isCacheablePath(rawTarget) {
  if (typeof rawTarget !== 'string' || rawTarget.length === 0) return false;
  if (rawTarget.includes('\0')) return false;
  const resolved = path.isAbsolute(rawTarget) ? rawTarget : null;
  if (!resolved) return false;
  if (resolved.includes('/node_modules/')) return true;
  return READONLY_PREFIXES.some((prefix) => resolved.startsWith(prefix));
}

if (process.env.TAIXU_DISABLE_BOOT_CACHE !== '1') {
  const origLstatSync = fs.lstatSync;
  const origExistsSync = fs.existsSync;
  const origRealpathSync = fs.realpathSync;
  const origRealpathNative = fs.realpathSync.native;

  const lstatCache = new Map();
  const realpathCache = new Map();
  const MAX_CACHE_ENTRIES = 8192;
  let active = true;

  function cacheSet(map, key, val) {
    if (map.size >= MAX_CACHE_ENTRIES) return;
    map.set(key, val);
  }

  function cachedLstat(target, options) {
    if (!active || (options && Object.keys(options).length > 0) || !isCacheablePath(target)) {
      return origLstatSync.call(fs, target, options);
    }
    const cached = lstatCache.get(target);
    if (cached !== undefined) {
      if (cached && cached.__err) throw cached.__err;
      return cached;
    }
    try {
      const stat = origLstatSync.call(fs, target);
      cacheSet(lstatCache, target, stat);
      return stat;
    } catch (err) {
      cacheSet(lstatCache, target, { __err: err });
      throw err;
    }
  }

  function cachedExists(target) {
    if (!active || !isCacheablePath(target)) {
      return origExistsSync.call(fs, target);
    }
    const cached = lstatCache.get(target);
    if (cached !== undefined) {
      return !(cached && cached.__err);
    }
    const ok = origExistsSync.call(fs, target);
    if (!ok) cacheSet(lstatCache, target, { __err: { code: 'ENOENT' } });
    return ok;
  }

  function makeCachedRealpath(origFn) {
    return function cachedRealpath(target, options) {
      if (!active || (options && typeof options === 'object' && options.encoding && options.encoding !== 'utf8') || !isCacheablePath(target)) {
        return origFn.call(fs, target, options);
      }
      const cached = realpathCache.get(target);
      if (cached !== undefined) {
        if (cached && cached.__err) throw cached.__err;
        return cached;
      }
      try {
        const res = origFn.call(fs, target, options);
        cacheSet(realpathCache, target, res);
        return res;
      } catch (err) {
        cacheSet(realpathCache, target, { __err: err });
        throw err;
      }
    };
  }

  try {
    fs.lstatSync = cachedLstat;
    fs.existsSync = cachedExists;
    const wrappedRealpath = makeCachedRealpath(origRealpathSync);
    wrappedRealpath.native = typeof origRealpathNative === 'function' ? makeCachedRealpath(origRealpathNative) : undefined;
    fs.realpathSync = wrappedRealpath;

    const timer = setTimeout(() => {
      active = false;
      fs.lstatSync = origLstatSync;
      fs.existsSync = origExistsSync;
      fs.realpathSync = origRealpathSync;
      lstatCache.clear();
      realpathCache.clear();
    }, WINDOW_MS);
    if (typeof timer.unref === 'function') timer.unref();
  } catch {
    // 若运行环境冻结了 fs 导出或不兼容，静默保持原生行为
  }
}
