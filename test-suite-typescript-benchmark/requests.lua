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

function init(args)
    -- start each thread at another file, so the mix holds from the first request
    next = (math.random(1, #raw))
end

function request()
    local r = raw[next]
    next = next % #raw + 1
    return r
end
