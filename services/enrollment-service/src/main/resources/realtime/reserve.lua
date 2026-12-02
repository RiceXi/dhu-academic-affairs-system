local student, op, round, target, key, id = unpack(ARGV, 1, 6)
local backlogLimit = integer(ARGV[7])
if op ~= 'REGISTER' and op ~= 'WITHDRAW' and op ~= 'WAITLIST' and op ~= 'CANCEL_WAITLIST' then
    return 'CONFLICT'
end
local idem = root .. 'idem:' .. op .. ':' .. student
local existing = redis.call('HGET', idem, key)
if existing then
    local body = redis.call('HGET', eventKey(existing), 'body')
    if not body then return 'UNAVAILABLE' end
    local event = cjson.decode(body)
    if event.roundId ~= round or event.target ~= target then return 'CONFLICT' end
    return body
end

local p, version = active()
if not p or redis.call('EXISTS', root .. 'admissions-paused') == 1 then return 'UNAVAILABLE' end
if not backlogLimit or redis.call('SCARD', root .. 'unsettled') >= backlogLimit then return 'UNAVAILABLE' end
local now = millis()
local config = redis.call('HMGET', p .. 'round:' .. round, 'phase', 'opens', 'closes',
    'withdraw', 'waitlist', 'rateLimit')
local phase, opens, closes, mode, waitlist = config[1], integer(config[2]), integer(config[3]), config[4], config[5]
if not phase then return 'ROUND_CLOSED' end
if (phase ~= 'SECOND' and phase ~= 'ADJUST') or not opens or not closes or closes <= opens
        or (mode ~= 'DIRECT' and mode ~= 'HOLD' and mode ~= 'DISABLED')
        or (phase == 'SECOND' and mode == 'HOLD') or (waitlist ~= '0' and waitlist ~= '1') then
    return 'UNAVAILABLE'
end
if now < opens or now >= closes then return 'ROUND_CLOSED' end
local rate = integer(config[6] or '60')
if not rate or rate < 1 then return 'UNAVAILABLE' end
local throttle = root .. 'rate:' .. student
local usedRequests = redis.call('INCR', throttle)
if usedRequests == 1 then redis.call('PEXPIRE', throttle, 1000) end
if usedRequests > rate then return 'RATE_LIMITED' end

local class, enrollment, due = target, id, nil
if op == 'WITHDRAW' then
    if mode == 'DISABLED' then return 'INELIGIBLE' end
    local source = redis.call('HMGET', p .. 'enrollment:' .. target, 'student', 'class')
    if not source[1] then return 'NOT_FOUND' end
    if source[1] ~= student then return 'FORBIDDEN' end
    if not source[2] then return 'UNAVAILABLE' end
    class, enrollment = source[2], target
end
if redis.call('SISMEMBER', p .. 'classes:' .. round, class) == 0 then return 'NOT_FOUND' end
local seats = available(p, class)
local rule = redis.call('HMGET', p .. 'class:' .. class, 'cost', 'tokens')
local cost, tokens = integer(rule[1]), tokensOf(rule[2])
if not seats or not cost or not tokens then return 'UNAVAILABLE' end
local profile = p .. 'student:' .. student
local activeClasses = p .. 'active:' .. student
local occupancy = p .. 'occupied:' .. student
local waitKey = p .. 'wait:' .. round .. ':' .. student
local waitLocks = p .. 'wait-lock:' .. round .. ':' .. student
local enrollmentLocks = p .. 'withdraw-lock'
local grant = redis.call('HGET', p .. 'allow:' .. class, student)
local credits = redis.call('HMGET', profile, 'used', 'max')
local used, maximum = integer(credits[1]), integer(credits[2])
if op ~= 'CANCEL_WAITLIST' then
    if not grant or grant == '' then return 'INELIGIBLE' end
    if grant ~= 'R' and grant ~= 'W' and grant ~= 'RW' then return 'UNAVAILABLE' end
    if not used or not maximum then return 'UNAVAILABLE' end
    if op == 'WITHDRAW' then
        if not string.find(grant, 'W', 1, true) then return 'INELIGIBLE' end
    elseif not string.find(grant, 'R', 1, true) then return 'INELIGIBLE' end
end

if op == 'REGISTER' or op == 'WAITLIST' then
    if redis.call('HEXISTS', activeClasses, class) == 1
            or redis.call('HEXISTS', waitKey, class) == 1
            or redis.call('HEXISTS', waitLocks, class) == 1 then return 'CONFLICT' end
    if used + cost > maximum then return 'INELIGIBLE' end
    for _, token in ipairs(tokens) do
        if redis.call('HEXISTS', occupancy, token) == 1 then return 'INELIGIBLE' end
    end
    if op == 'REGISTER' and seats == 0 then return 'FULL' end
    if op == 'WAITLIST' then
        if waitlist ~= '1' then return 'WAITLIST_DISABLED' end
        if seats > 0 then return 'CONFLICT' end
    end
elseif op == 'WITHDRAW' then
    if redis.call('HGET', activeClasses, class) ~= enrollment then return 'CONFLICT' end
    if redis.call('HEXISTS', enrollmentLocks, enrollment) == 1 then return 'CONFLICT' end
    if used < cost then return 'UNAVAILABLE' end
    for _, token in ipairs(tokens) do
        if redis.call('HGET', occupancy, token) ~= enrollment then return 'UNAVAILABLE' end
    end
    if mode == 'HOLD' then
        local nextTime = redis.call('ZRANGEBYSCORE', p .. 'releases:' .. round, '(' .. now, '+inf', 'WITHSCORES', 'LIMIT', 0, 1)
        due = integer(nextTime[2])
        if not due or integer(nextTime[1]) ~= due then return 'UNAVAILABLE' end
    end
else
    enrollment = redis.call('HGET', waitKey, class)
    if not enrollment then return 'NOT_FOUND' end
    if redis.call('HEXISTS', waitLocks, class) == 1 then return 'CONFLICT' end
end

local body = cjson.encode({requestId=id, student=student, operation=op, roundId=round, target=target,
    teachingClassId=class, enrollmentId=enrollment, status='PENDING', releaseAt=due or cjson.null})
if op == 'REGISTER' then
    redis.call('HINCRBY', p .. 'available', class, -1)
    redis.call('HSET', activeClasses, class, id)
    redis.call('HINCRBY', profile, 'used', cost)
    for _, token in ipairs(tokens) do redis.call('HSET', occupancy, token, id) end
elseif op == 'WITHDRAW' then
    redis.call('HSET', enrollmentLocks, enrollment, id)
else
    redis.call('HSET', waitLocks, class, id)
end
redis.call('HINCRBY', p .. 'unsettled-count', class, 1)
redis.call('HSET', eventKey(id), 'body', body, 'version', version)
redis.call('HSET', idem, key, id)
redis.call('INCR', p .. 'revision')
redis.call('SADD', root .. 'unsettled', id)
redis.call('ZADD', root .. 'outbox', now, id)
return body
