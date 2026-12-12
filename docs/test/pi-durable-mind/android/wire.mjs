const purposeCodes = new Set(['NATIVE_NOTICE_REVIEW', 'RECIPE_HEALTH_REVIEW', 'APP_WORK', 'SOURCE_JOB', 'HOME_JOB', 'MEMORY_JOB', 'REASON_JOB']);
const occurrenceId = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const canonicalNumber = s => /^[1-9][0-9]{0,17}$/.test(s) && Number.isSafeInteger(Number(s)) ? Number(s) : null;

export function parseWake(frame, now) {
  if (typeof frame !== 'string' || !/^[!-~]{1,128}$/.test(frame) || !Number.isSafeInteger(now) || now < 1) return null;
  const bits = frame.split('|');
  if (bits.length !== 9 || bits[0] !== 'LM1' || bits[1] !== 'W' || !occurrenceId.test(bits[2]) || !purposeCodes.has(bits[6])) return null;
  const validKind = bits[6] === 'NATIVE_NOTICE_REVIEW' ? bits[7] === 'NOTICE' && bits[8] === 'FRESH'
    : bits[6] === 'APP_WORK' ? ['HOME_REVIEW','SOURCE_REFRESH','CHAT_EDIT'].includes(bits[7]) && bits[8] === 'FRESH'
    : bits[6] === 'SOURCE_JOB' ? ['SOURCE_BEGIN','SOURCE_SYNCED','SOURCE_BLOCKED','SOURCE_FAILED','SOURCE_SKIPPED'].includes(bits[7]) && bits[8] === 'FRESH'
    : bits[6] === 'HOME_JOB' ? ['HOME_BEGIN','HOME_APPLIED','HOME_QUIET','HOME_SUPERSEDED'].includes(bits[7]) && bits[8] === 'FRESH'
    : bits[6] === 'MEMORY_JOB' ? ['MEMORY_BEGIN','MEMORY_REVIEWED','MEMORY_SKIPPED'].includes(bits[7]) && bits[8] === 'FRESH'
    : bits[6] === 'REASON_JOB' ? ['REASON_CHAT','REASON_REPAIR','REASON_HOME_MANUAL','REASON_HOME_AUTO','REASON_VOICE','REASON_RETURNED','REASON_INTERRUPTED'].includes(bits[7]) && bits[8] === 'FRESH'
    : bits[7] === 'NONE' && bits[8] === 'UNKNOWN';
  if (!validKind) return null;
  const generation = canonicalNumber(bits[3]);
  const revision = canonicalNumber(bits[4]);
  const expiry = canonicalNumber(bits[5]);
  if (!generation || !revision || !expiry || expiry <= now || expiry - now > 600_000) return null;
  if (bits[6] === 'APP_WORK' && generation !== 2) return null;
  if (['SOURCE_JOB','HOME_JOB','MEMORY_JOB','REASON_JOB'].includes(bits[6]) && (generation !== 3 || revision > now || now - revision >= 86_400_000 || expiry - now > 120_000)) return null;
  if (bits[6] === 'REASON_JOB' && now - revision >= 600_000) return null;
  return { occurrence: bits[2], generation, revision, expiry, purpose: bits[6], kind: bits[7] };
}

