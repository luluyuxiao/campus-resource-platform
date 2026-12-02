-- Called with an activity row lock after reading every durable order for this activity.
-- An interrupted rebuild can leave an absent bucket, which rejects admission until a successful rebuild.
redis.call('DEL', KEYS[1])
return redis.call('HSET', KEYS[1], unpack(ARGV))
