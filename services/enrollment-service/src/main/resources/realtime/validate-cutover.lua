-- Resumable operator command on the dedicated Redis primary. The importer seals the target before checking it.
local root, expected, target = 'dhu:rt:', ARGV[1], ARGV[2]
if not expected or not target or expected == target or not target:match('^[%w_%-]+$')
        or (expected ~= '' and not expected:match('^[%w_%-]+$')) then return 'INVALID_VERSION' end
if (redis.call('GET', root .. 'active') or '') ~= expected then return 'STALE_VERSION' end
local initial = expected == ''
if not initial and redis.call('GET', root .. 'admissions-paused') ~= '1' then return 'NOT_PAUSED' end
if redis.call('SCARD', root .. 'unsettled') ~= 0 or redis.call('ZCARD', root .. 'holds') ~= 0 then return 'BUSY' end
local old, new = root .. 'v:' .. expected .. ':', root .. 'v:' .. target .. ':'
if redis.call('GET', new .. 'ready') ~= '1' or redis.call('EXISTS', new .. 'published') == 1 then return 'NOT_STAGED' end
local state, work, seen = new .. 'cutover', new .. 'cutover-keys', new .. 'cutover-seen'
local roundDirectory = new .. 'round-directory'
local revision = initial and '0' or (redis.call('GET', old .. 'revision') or '0')
local proof = redis.call('HMGET', state, 'format', 'source', 'revision', 'status')
if proof[1] ~= '2' or proof[2] ~= expected or proof[3] ~= revision then
    local manifest = redis.pcall('HMGET', new .. 'manifest', 'sourceSha256', 'cutoff', 'term')
    if not manifest[1] or #manifest[1] ~= 64 or not manifest[1]:match('^%x+$')
            or not manifest[2] or manifest[2] == '' or not manifest[3] or manifest[3] == '' then return 'NO_MANIFEST' end
    if not initial and redis.call('HGET', old .. 'manifest', 'term') ~= manifest[3] then return 'MISMATCH' end
    redis.call('UNLINK', state, work, seen, roundDirectory)
    redis.call('HSET', state, 'format', '2', 'source', expected, 'revision', revision, 'status', 'CHECKING',
        'side', initial and 'new' or 'old', 'cursor', '0')
elseif proof[4] ~= 'CHECKING' then return proof[4] end

local function finish(status)
    redis.call('UNLINK', work, seen)
    redis.call('HSET', state, 'status', status)
    if status ~= 'VERIFIED' then redis.call('UNLINK', roundDirectory) end
    return status
end

local function integer(s)
    if not s or not s:match('^%d+$') or (#s > 1 and s:sub(1, 1) == '0') then return nil end
    local value = tonumber(s)
    if value <= 9007199254740991 then return value end
end

local function id(s) return s and s:match('^[1-9]%d*$') end
local kinds = {available='hash', round='hash', classes='set', class='hash', allow='hash', student='hash',
    active='hash', occupied='hash', enrollment='hash', wait='hash', releases='zset'}
local lengths = {hash='HLEN', set='SCARD', zset='ZCARD'}
local scans = {hash='HSCAN', set='SSCAN', zset='ZSCAN'}
local control = {ready=true, manifest=true, cutover=true, ['cutover-keys']=true, ['cutover-seen']=true, ['round-directory']=true}
local side = redis.call('HGET', state, 'side')
local source = side == 'old' and old or new

-- Old pass checks key presence; staged pass checks types, cardinalities and each member/value.
-- Equal cardinalities plus staged membership rule out both missing and extra fields, including sets and calendars.
if redis.call('LLEN', work) == 0 then
    if redis.call('HGET', state, 'enumerated') == '1' then
        if side == 'old' then
            redis.call('HSET', state, 'side', 'new', 'cursor', '0', 'enumerated', '0')
            return 'MORE'
        end
        if redis.call('HEXISTS', state, 'round') == 0 or redis.call('HEXISTS', state, 'student') == 0 then
            return finish('MISMATCH')
        end
        if initial then
            local expectedEntries = integer(redis.call('HGET', new .. 'manifest', 'initialEntries'))
            if expectedEntries ~= tonumber(redis.call('HGET', state, 'entries')) then return finish('MISMATCH') end
        end
        return finish('VERIFIED')
    end
    local page = redis.call('SCAN', redis.call('HGET', state, 'cursor'), 'MATCH', source .. '*', 'COUNT', 100)
    redis.call('HSET', state, 'cursor', page[1])
    if page[1] == '0' then redis.call('HSET', state, 'enumerated', '1') end
    for _, key in ipairs(page[2]) do
        local suffix = key:sub(#source + 1)
        -- A drained active generation can retain zero counters and previous publication metadata.
        local oldInternal = side == 'old' and (suffix == 'published' or suffix == 'revision' or suffix == 'unsettled-count')
        if not control[suffix] and not oldInternal then redis.call('RPUSH', work, suffix) end
    end
end
local suffix = redis.call('LINDEX', work, 0)
if not suffix then return 'MORE' end
local family, owner = suffix:match('^([^:]+):(.+)$')
if suffix == 'available' then family = suffix end
local kind = kinds[family]
if family == 'available' and owner then return finish('MISMATCH') end
if not kind or redis.call('TYPE', new .. suffix).ok ~= kind
        or (not initial and redis.call('TYPE', old .. suffix).ok ~= kind) then return finish('MISMATCH') end

local key = new .. suffix
local function validTokens(value)
    if not value then return false end
    if value == '' then return true end
    local used = {}
    for token in (value .. ','):gmatch('([^,]*),') do
        if not token:match('^[%w_%.%-]+$') or used[token] then return false end
        used[token] = true
    end
    return true
end

local function validRow()
    if family == 'round' then
        local r = redis.call('HMGET', key, 'phase', 'opens', 'closes', 'withdraw', 'waitlist', 'rateLimit')
        local opens, closes, limit = integer(r[2]), integer(r[3]), integer(r[6] or '60')
        return id(owner) and (r[1] == 'SECOND' or r[1] == 'ADJUST') and opens and closes and opens < closes
            and (r[4] == 'DIRECT' or r[4] == 'DISABLED' or (r[4] == 'HOLD' and r[1] == 'ADJUST'))
            and (r[4] ~= 'HOLD' or redis.call('TYPE', new .. 'releases:' .. owner).ok == 'zset')
            and (r[5] == '0' or r[5] == '1') and limit and limit > 0
            and redis.call('TYPE', new .. 'classes:' .. owner).ok == 'set'
    elseif family == 'classes' or family == 'releases' then
        return id(owner) and redis.call('EXISTS', new .. 'round:' .. owner) == 1
    elseif family == 'class' then
        local r = redis.call('HMGET', key, 'cost', 'tokens')
        return id(owner) and integer(r[1]) and validTokens(r[2]) and redis.call('HEXISTS', new .. 'available', owner) == 1
    elseif family == 'student' then
        local r = redis.call('HMGET', key, 'used', 'max')
        return integer(r[1]) and integer(r[2])
    elseif family == 'allow' then
        return id(owner) and redis.call('EXISTS', new .. 'class:' .. owner) == 1
    elseif family == 'active' or family == 'occupied' then
        return redis.call('EXISTS', new .. 'student:' .. owner) == 1
    elseif family == 'enrollment' then
        local r = redis.call('HMGET', key, 'student', 'class')
        return r[1] and id(r[2]) and redis.call('EXISTS', new .. 'student:' .. r[1], new .. 'class:' .. r[2]) == 2
    elseif family == 'wait' then
        local round, subject = owner:match('^([1-9]%d*):(.+)$')
        return round and redis.call('EXISTS', new .. 'round:' .. round, new .. 'student:' .. subject) == 2
    end
    return true
end

local function validEntry(field, value)
    if family == 'available' then
        return id(field) and integer(value) and redis.call('EXISTS', new .. 'class:' .. field) == 1
    elseif family == 'classes' then
        return id(field) and redis.call('EXISTS', new .. 'class:' .. field) == 1
    elseif family == 'allow' then
        return (value == '' or value == 'R' or value == 'W' or value == 'RW')
            and redis.call('EXISTS', new .. 'student:' .. field) == 1
    elseif family == 'active' then
        local r = redis.call('HMGET', new .. 'enrollment:' .. value, 'student', 'class')
        if r[1] ~= owner or r[2] ~= field then return false end
        local tokens = redis.call('HGET', new .. 'class:' .. field, 'tokens')
        if not tokens then return false end
        for token in tokens:gmatch('[^,]+') do
            if redis.call('HGET', new .. 'occupied:' .. owner, token) ~= value then return false end
        end
        return true
    elseif family == 'occupied' then
        return field:match('^[%w_%.%-]+$') and value ~= ''
    elseif family == 'wait' then
        local round = owner:match('^([^:]+):')
        return value ~= '' and redis.call('SISMEMBER', new .. 'classes:' .. round, field) == 1
    elseif family == 'releases' then
        return integer(field) and field == value
    end
    return true
end

local function matchesOld(field, value)
    local baseline = old .. suffix
    if kind == 'hash' then return redis.call('HGET', baseline, field) == value end
    if kind == 'set' then return redis.call('SISMEMBER', baseline, field) == 1 end
    return redis.call('ZSCORE', baseline, field) == value
end

if side == 'new' then
    local cursor = redis.call('HGET', state, 'fieldCursor') or '0'
    local function checkPage()
        if cursor == '0' then
            if not validRow() then return false end
            local size = redis.call(lengths[kind], key)
            if not initial and size ~= redis.call(lengths[kind], old .. suffix) then return false end
            -- SCAN may return a key more than once. Count the independent opening inventory only once per key.
            if initial and redis.call('SADD', seen, suffix) == 1 then redis.call('HINCRBY', state, 'entries', size) end
            if family == 'round' then redis.call('SADD', roundDirectory, owner) end
            if family == 'round' or family == 'student' then redis.call('HSET', state, family, '1') end
        end
        local page = redis.call(scans[kind], key, cursor, 'COUNT', 100)
        local stride = kind == 'set' and 1 or 2
        for i = 1, #page[2], stride do
            local field, value = page[2][i], page[2][i+1]
            if not validEntry(field, value) or (not initial and not matchesOld(field, value)) then return false end
        end
        return page[1]
    end
    -- A malformed referenced key can have the wrong Redis type before its own turn in the scan.
    local ok, nextCursor = pcall(checkPage)
    if not ok or not nextCursor then return finish('MISMATCH') end
    if nextCursor ~= '0' then
        redis.call('HSET', state, 'fieldCursor', nextCursor)
        return 'MORE'
    end
end
redis.call('LPOP', work)
redis.call('HDEL', state, 'fieldCursor')
return 'MORE'
