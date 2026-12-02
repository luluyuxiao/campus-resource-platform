local values = redis.call('HMGET', KEYS[1], 'epoch', 'starts', 'ends', 'remaining', 'pending', 'u:' .. ARGV[1])
if not values[1] then return {'UNAVAILABLE'} end
local epoch = values[1]
local digits = string.gsub(epoch, '-', '')
if #epoch ~= 36 or #digits ~= 32 or string.find(digits, '[^0-9a-f]')
    or string.sub(epoch, 9, 9) ~= '-' or string.sub(epoch, 14, 14) ~= '-'
    or string.sub(epoch, 19, 19) ~= '-' or string.sub(epoch, 24, 24) ~= '-' then
    return redis.error_reply('INVALID_CLAIM_GATE')
end
local starts, ends, remaining, pending = tonumber(values[2]), tonumber(values[3]), tonumber(values[4]), tonumber(values[5])
if not starts or not ends or starts >= ends or not remaining or not pending
    or remaining < 0 or pending < 0 or remaining ~= math.floor(remaining) or pending ~= math.floor(pending)
    or remaining + pending > 1000 then
    return redis.error_reply('INVALID_CLAIM_GATE')
end
if values[6] and values[6] ~= '' then return {'REPEAT', values[1], values[6]} end
local clock = redis.call('TIME')
local now = tonumber(clock[1]) * 1000 + math.floor(tonumber(clock[2]) / 1000)
if now < starts or now >= ends then return {'CLOSED'} end
if remaining == 0 then return {'SOLD_OUT'} end

-- One write updates every field. Lua does not roll back earlier Redis commands when a later command errors.
local draft = 'P:' .. ARGV[2] .. ':' .. string.format('%.0f', now)
redis.call('HSET', KEYS[1], 'remaining', remaining - 1, 'pending', pending + 1, 'u:' .. ARGV[1], draft)
return {'RESERVED', values[1], draft}
