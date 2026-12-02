-- Standalone operator command. KEYS deliberately unused on the required single primary.
-- ARGV[1] expected active generation (empty for first publish); ARGV[2] staged generation.
local root, expected, next = 'dhu:rt:', ARGV[1], ARGV[2]
if not next or not string.match(next, '^[%w_%-]+$') or expected == next then return 'INVALID_VERSION' end
local p = root .. 'v:' .. next .. ':'
local current = redis.call('GET', root .. 'active') or ''
if current ~= expected then return 'STALE_VERSION' end
if expected ~= '' and redis.call('GET', root .. 'admissions-paused') ~= '1' then return 'NOT_PAUSED' end
if redis.call('GET', p .. 'ready') ~= '1' or redis.call('EXISTS', p .. 'published') == 1 then return 'NOT_STAGED' end
local manifest = redis.call('HMGET', p .. 'manifest', 'sourceSha256', 'cutoff', 'term')
if not manifest[1] or #manifest[1] ~= 64 or not string.match(manifest[1], '^%x+$')
        or not manifest[2] or manifest[2] == '' or not manifest[3] or manifest[3] == '' then return 'NO_MANIFEST' end
if redis.call('SCARD', root .. 'unsettled') ~= 0 or redis.call('ZCARD', root .. 'holds') ~= 0 then return 'BUSY' end
if expected ~= '' then
    local old = root .. 'v:' .. expected .. ':'
    local revision = redis.call('GET', old .. 'revision') or '0'
    local proof = redis.call('HMGET', p .. 'cutover', 'source', 'revision', 'status')
    if proof[1] ~= expected or proof[2] ~= revision or proof[3] ~= 'VERIFIED' then return 'NOT_VERIFIED' end
end
redis.call('SET', p .. 'published', '1')
redis.call('SET', root .. 'active', next)
redis.call('DEL', root .. 'admissions-paused')
return 'OK'
