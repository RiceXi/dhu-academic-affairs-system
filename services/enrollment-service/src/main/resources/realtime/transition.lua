local action, id = ARGV[1], ARGV[2]
local k = eventKey(id)
local raw = redis.call('HGET', k, 'body')
if not raw then return 'UNAVAILABLE' end
local e = cjson.decode(raw)
-- SQL/Kafka replays may carry an earlier status. Match every immutable fact before touching the receipt.
local due = e.releaseAt == cjson.null and '' or string.format('%.0f', e.releaseAt)
if e.requestId ~= id or e.student ~= ARGV[3] or e.operation ~= ARGV[4] or e.roundId ~= ARGV[5]
    or e.target ~= ARGV[6] or e.teachingClassId ~= ARGV[7] or e.enrollmentId ~= ARGV[8] or due ~= ARGV[9] then
    return 'UNAVAILABLE'
end
if action == 'published' then
    if e.status == 'PENDING' then
        e.status = 'ACCEPTED'
        redis.call('HSET', k, 'body', cjson.encode(e))
    end
    redis.call('ZREM', root .. 'outbox', id)
    return 'OK'
end
if action == 'confirmed' and e.status == 'CONFIRMED' then return 'OK' end
if action == 'rejected' and e.status == 'REJECTED' then return 'OK' end
if action == 'release' and redis.call('HGET', k, 'released') == '1' then return 'OK' end
local p, version = active()
if not p or redis.call('HGET', k, 'version') ~= version then return 'UNAVAILABLE' end
local class, student, enrollment = e.teachingClassId, e.student, e.enrollmentId
local countKey = p .. 'unsettled-count'
local unsettled = integer(redis.call('HGET', countKey, class))
if not unsettled or unsettled <= 0 then return 'UNAVAILABLE' end

if action == 'release' then
    if e.status ~= 'CONFIRMED' or e.operation ~= 'WITHDRAW' or e.releaseAt == cjson.null then return 'UNAVAILABLE' end
    if tonumber(redis.call('ZSCORE', root .. 'holds', id)) ~= e.releaseAt
        or millis() < e.releaseAt or not available(p, class) then return 'UNAVAILABLE' end
    redis.call('HINCRBY', p .. 'available', class, 1)
    redis.call('HINCRBY', countKey, class, -1)
    redis.call('ZREM', root .. 'holds', id)
    redis.call('HSET', k, 'released', '1')
    return 'OK'
end

if action ~= 'confirmed' and action ~= 'rejected' then return 'UNAVAILABLE' end
if e.status ~= 'PENDING' and e.status ~= 'ACCEPTED' then return 'UNAVAILABLE' end
if redis.call('SISMEMBER', root .. 'unsettled', id) ~= 1 then return 'UNAVAILABLE' end
local op = e.operation
local waitKey = p .. 'wait:' .. e.roundId .. ':' .. student
local waitLocks = p .. 'wait-lock:' .. e.roundId .. ':' .. student
local activeClasses = p .. 'active:' .. student

-- Both a rejected registration and a confirmed withdrawal relinquish the same student resources.
local function removeEnrollment()
    if redis.call('HGET', activeClasses, class) ~= enrollment then return false end
    local profile = p .. 'student:' .. student
    local occupancy = p .. 'occupied:' .. student
    local used = integer(redis.call('HGET', profile, 'used'))
    local rule = redis.call('HMGET', p .. 'class:' .. class, 'cost', 'tokens')
    local cost, tokens = integer(rule[1]), tokensOf(rule[2])
    if not used or not cost or used < cost or not tokens or not available(p, class) then return false end
    for _, token in ipairs(tokens) do
        if redis.call('HGET', occupancy, token) ~= enrollment then return false end
    end
    redis.call('HDEL', activeClasses, class)
    if cost > 0 then redis.call('HINCRBY', profile, 'used', -cost) end
    for _, token in ipairs(tokens) do redis.call('HDEL', occupancy, token) end
    return true
end

local confirm = action == 'confirmed'
local hold = false
if op == 'REGISTER' then
    if confirm then
        if redis.call('HGET', activeClasses, class) ~= enrollment then return 'UNAVAILABLE' end
        redis.call('HSET', p .. 'enrollment:' .. enrollment, 'student', student, 'class', class)
    else
        if not removeEnrollment() then return 'UNAVAILABLE' end
        redis.call('HINCRBY', p .. 'available', class, 1)
    end
elseif op == 'WITHDRAW' then
    if redis.call('HGET', p .. 'withdraw-lock', enrollment) ~= id then return 'UNAVAILABLE' end
    if confirm then
        if not removeEnrollment() then return 'UNAVAILABLE' end
        if e.releaseAt == cjson.null then
            redis.call('HINCRBY', p .. 'available', class, 1)
        else
            hold = true
            redis.call('ZADD', root .. 'holds', e.releaseAt, id)
        end
    end
    redis.call('HDEL', p .. 'withdraw-lock', enrollment)
elseif op == 'WAITLIST' or op == 'CANCEL_WAITLIST' then
    if redis.call('HGET', waitLocks, class) ~= id then return 'UNAVAILABLE' end
    if confirm then
        if op == 'WAITLIST' then redis.call('HSET', waitKey, class, enrollment)
        else
            if redis.call('HGET', waitKey, class) ~= enrollment then return 'UNAVAILABLE' end
            redis.call('HDEL', waitKey, class)
        end
    end
    redis.call('HDEL', waitLocks, class)
else
    return 'UNAVAILABLE'
end

if not hold then redis.call('HINCRBY', countKey, class, -1) end
e.status = confirm and 'CONFIRMED' or 'REJECTED'
redis.call('HSET', k, 'body', cjson.encode(e))
redis.call('ZREM', root .. 'outbox', id)
redis.call('SREM', root .. 'unsettled', id)
return 'OK'
