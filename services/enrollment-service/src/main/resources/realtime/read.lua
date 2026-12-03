local action = ARGV[1]
if action == 'pending' then
    local ids = redis.call('ZRANGE', root .. 'outbox', 0, tonumber(ARGV[2])-1)
    local events = {}
    for _, id in ipairs(ids) do
        local body = redis.call('HGET', eventKey(id), 'body')
        if not body then return 'UNAVAILABLE' end
        events[#events+1] = body
    end
    return '[' .. table.concat(events, ',') .. ']'
end
if action == 'find' then
    local body = redis.call('HGET', eventKey(ARGV[3]), 'body')
    if body then
        if cjson.decode(body).student ~= ARGV[2] then return 'FORBIDDEN' end
        return body
    end
    if not active() then return 'UNAVAILABLE' end
    return 'NOT_FOUND'
end
local p = active()
if not p then return 'UNAVAILABLE' end
local round, class = ARGV[2], ARGV[3]
if redis.call('SISMEMBER', p .. 'classes:' .. round, class) == 0 then return 'NOT_FOUND' end
if action == 'waiting' then
    return tostring(redis.call('HEXISTS', p .. 'wait:' .. round .. ':' .. ARGV[4], class))
end
if action == 'availability' then
    local count = integer(redis.call('HGET', p .. 'unsettled-count', class) or '0')
    if count ~= 0 then return 'UNAVAILABLE' end
    local seats = available(p, class)
    if seats then return tostring(seats) end
end
return 'UNAVAILABLE'
