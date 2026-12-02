local values = redis.call('HMGET', KEYS[1], 'epoch', 'ends', 'pending')
if values[1] ~= ARGV[1] or values[3] ~= '0' then return 0 end
local clock = redis.call('TIME')
local now = tonumber(clock[1]) * 1000 + math.floor(tonumber(clock[2]) / 1000)
if not tonumber(values[2]) or now < tonumber(values[2]) then return 0 end
return redis.call('DEL', KEYS[1])
