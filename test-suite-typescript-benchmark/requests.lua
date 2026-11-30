-- Sends HttpArena's request files in turn: REQUESTS names them, separated by commas, below requests/.
-- Each wrk thread loads them once and rotates through them, as HttpArena's gcannon does with --raw.
local dir = os.getenv("REQUESTS_DIR") or "requests"
local names = os.getenv("REQUESTS") or "get.raw"
local raw = {}
for name in string.gmatch(names, "[^,]+") do
    local file = assert(io.open(dir .. "/" .. name, "rb"))
    local text = file:read("*a")
    file:close()
    -- the files end where the request ends: nothing after the last CRLF of the headers or the body
    raw[#raw + 1] = text
end
local next = 1
local threads = 0

-- in the main state of wrk: each thread is given a number of its own, as the global id of its state
function setup(thread)
    threads = threads + 1
    thread:set("id", threads)
end

function init(args)
    -- start each thread at another file, so the mix holds from the first request. Every thread has a state of its
    -- own, whose generator starts from the same seed unless it is given one
    math.randomseed(os.time() + (id or 0) * 7919)
    next = (math.random(1, #raw))
end

function request()
    local r = raw[next]
    next = next % #raw + 1
    return r
end
