-- The JDBC caller checks the durable class and holds its row lock for this comparison and update.
local p, version = active()
if not p or redis.call('GET', root .. 'admissions-paused') ~= '1'
        or redis.call('GET', root .. 'repair-generation') ~= version then return '0' end
local round, class = ARGV[1], ARGV[2]
local observed, expected = integer(ARGV[3]), integer(ARGV[4])
if not expected or not observed or expected > 2147483647 then return '0' end
if redis.call('SISMEMBER', p .. 'classes:' .. round, class) == 0 then return '0' end
if integer(redis.call('HGET', p .. 'unsettled-count', class) or '0') ~= 0 then return '0' end
if available(p, class) ~= observed then return '0' end
redis.call('HSET', p .. 'available', class, ARGV[4])
redis.call('INCR', p .. 'revision')
return '1'
