-- Single Redis primary. Every script is prefixed with these read-only helpers.
local root = 'dhu:rt:'
local function active()
    local v = redis.call('GET', root .. 'active')
    if not v then return nil end
    local prefix = root .. 'v:' .. v .. ':'
    if redis.call('GET', prefix .. 'ready') ~= '1' then return nil end
    return prefix, v
end

local function millis()
    local time = redis.call('TIME')
    return tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
end

local function integer(value)
    if not value or not string.match(value, '^%d+$') or (#value > 1 and string.sub(value, 1, 1) == '0') then return nil end
    local n = tonumber(value)
    if not n or n > 9007199254740991 then return nil end
    return n
end

local function eventKey(id) return root .. 'event:' .. id end
local function available(p, class)
    return integer(redis.call('HGET', p .. 'available', class))
end
local function tokensOf(raw)
    if not raw then return nil end
    if raw == '' then return {} end
    local list, seen = {}, {}
    for token in string.gmatch(raw .. ',', '([^,]*),') do
        if not string.match(token, '^[%w_%.%-]+$') or seen[token] then return nil end
        list[#list+1], seen[token] = token, true
    end
    return list
end
