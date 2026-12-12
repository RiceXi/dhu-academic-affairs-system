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
if action == 'round-directory' then
    local term = redis.call('HGET', p .. 'manifest', 'term')
    if not term then return 'UNAVAILABLE' end
    if term ~= ARGV[2] then return '[]' end
    local directory = p .. 'round-directory'
    local count = redis.call('SCARD', directory)
    -- Read only the validated index for the active generation and bound work on the shared primary.
    if count == 0 or count > 200 then return 'UNAVAILABLE' end
    local result, class = {}, ARGV[3]
    for _, id in ipairs(redis.call('SMEMBERS', directory)) do
        if class == '' or redis.call('SISMEMBER', p .. 'classes:' .. id, class) == 1 then
            local row = redis.call('HMGET', p .. 'round:' .. id, 'phase', 'opens', 'closes')
            local opens, closes = integer(row[2]), integer(row[3])
            if (row[1] ~= 'SECOND' and row[1] ~= 'ADJUST') or not opens or not closes
                    or opens >= closes then return 'UNAVAILABLE' end
            result[#result+1] = cjson.encode({id=id, phase=row[1], opensMs=row[2], closesMs=row[3]})
        end
    end
    return '[' .. table.concat(result, ',') .. ']'
end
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
