-- Standalone resumable, bounded comparison against the drained active generation.
-- A publisher must freeze the staged generation after setting ready. Only this checker writes cutover state.
local root, expected, next = 'dhu:rt:', ARGV[1], ARGV[2]
if not expected or not next or expected == next or not string.match(expected, '^[%w_%-]+$')
        or not string.match(next, '^[%w_%-]+$') then return 'INVALID_VERSION' end
if redis.call('GET', root .. 'active') ~= expected then return 'STALE_VERSION' end
if redis.call('GET', root .. 'admissions-paused') ~= '1' then return 'NOT_PAUSED' end
if redis.call('SCARD', root .. 'unsettled') ~= 0 or redis.call('ZCARD', root .. 'holds') ~= 0 then return 'BUSY' end
local old, new = root .. 'v:' .. expected .. ':', root .. 'v:' .. next .. ':'
if redis.call('GET', new .. 'ready') ~= '1' or redis.call('EXISTS', new .. 'published') == 1 then return 'NOT_STAGED' end
local state, work = new .. 'cutover', new .. 'cutover-keys'
local revision = redis.call('GET', old .. 'revision') or '0'
local progress = redis.call('HMGET', state, 'source', 'revision', 'status')
if progress[1] ~= expected or progress[2] ~= revision then
    redis.call('DEL', state, work)
    redis.call('HSET', state, 'source', expected, 'revision', revision, 'status', 'CHECKING', 'cursor', '0')
elseif progress[3] == 'MISMATCH' then return 'MISMATCH'
elseif progress[3] == 'VERIFIED' then return 'VERIFIED' end

-- One keyspace SCAN page and at most one student's HSCAN page per call. No KEYS or full-table read.
if redis.call('LLEN', work) == 0 then
    if redis.call('HGET', state, 'enumerated') == '1' then
        redis.call('HSET', state, 'status', 'VERIFIED')
        return 'VERIFIED'
    end
    local page = redis.call('SCAN', redis.call('HGET', state, 'cursor'), 'MATCH', old .. '*', 'COUNT', 100)
    redis.call('HSET', state, 'cursor', page[1])
    if page[1] == '0' then redis.call('HSET', state, 'enumerated', '1') end
    for _, key in ipairs(page[2]) do
        local suffix = string.sub(key, #old+1)
        if string.match(suffix, '^active:') or string.match(suffix, '^occupied:')
                or string.match(suffix, '^student:') or string.match(suffix, '^wait:') then
            redis.call('RPUSH', work, suffix)
        end
    end
end
local suffix = redis.call('LINDEX', work, 0)
if not suffix then return 'MORE' end

local function mismatch()
    redis.call('HSET', state, 'status', 'MISMATCH')
    return 'MISMATCH'
end
if string.match(suffix, '^student:') then
    local used = redis.call('HGET', old .. suffix, 'used')
    if not used or redis.call('HGET', new .. suffix, 'used') ~= used then return mismatch() end
else
    local page = redis.call('HSCAN', old .. suffix, redis.call('HGET', state, 'fieldCursor') or '0', 'COUNT', 100)
    local owner = string.match(suffix, '^active:(.*)$')
    for i=1,#page[2],2 do
        local field, value = page[2][i], page[2][i+1]
        if redis.call('HGET', new .. suffix, field) ~= value then return mismatch() end
        if owner then
            local row = redis.call('HMGET', new .. 'enrollment:' .. value, 'student', 'class')
            if row[1] ~= owner or row[2] ~= field then return mismatch() end
        end
    end
    if page[1] ~= '0' then
        redis.call('HSET', state, 'fieldCursor', page[1])
        return 'MORE'
    end
end
redis.call('LPOP', work)
redis.call('HDEL', state, 'fieldCursor')
return 'MORE'
