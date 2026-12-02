local field = 'u:' .. ARGV[1]
local values = redis.call('HMGET', KEYS[1], 'epoch', field, 'pending', 'remaining')
if values[1] ~= ARGV[2] or values[2] ~= 'P:' .. ARGV[3] then return 0 end
local pending, remaining = tonumber(values[3]), tonumber(values[4])
if not pending or not remaining or pending <= 0 or remaining < 0
    or pending ~= math.floor(pending) or remaining ~= math.floor(remaining) or pending + remaining > 1000 then
    return redis.error_reply('INVALID_CLAIM_GATE')
end
if ARGV[4] == 'durable' then
    redis.call('HSET', KEYS[1], field, 'D:' .. ARGV[3], 'pending', pending - 1)
else
    redis.call('HSET', KEYS[1], field, '', 'pending', pending - 1, 'remaining', remaining + 1)
    redis.call('HDEL', KEYS[1], field)
end
return 1
