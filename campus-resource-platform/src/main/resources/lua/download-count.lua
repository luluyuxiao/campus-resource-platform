-- KEYS[1]: per-user/resource marker; KEYS[2]: live download delta Hash.
-- ARGV[1]: marker TTL in seconds; ARGV[2]: resource ID.
if not redis.call('SET', KEYS[1], '1', 'NX', 'EX', ARGV[1]) then
    return 0
end

local increment = redis.pcall('HINCRBY', KEYS[2], ARGV[2], 1)
if type(increment) == 'table' and increment.err then
    -- Lua errors do not roll back writes. This invocation owns the marker.
    redis.call('DEL', KEYS[1])
    return increment
end

return 1
