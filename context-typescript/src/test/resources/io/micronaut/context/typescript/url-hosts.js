// what a URL makes of a host, or that it is refused
const host = (url) => {
    try {
        return new URL(url).host;
    } catch (e) {
        return e.name;
    }
};
const hosts = (names, scheme = "http://") => JSON.stringify(Object.fromEntries(names.map((name) => [name.replace("\u007f", "DEL"), host(scheme + name + "/")])));

// The hosts of URLs, as the URL standard reads and writes them. What each method returns is what Node.js returns.
export class UrlHosts {
    addresses() {
        return hosts([
            "[::]", "[::1]", "[1::]", "[0:0:0:0:0:0:0:1]", "[00:0::1]", "[0001:0002:0003:0004:0005:0006:0007:0008]",
            "[2001:DB8::1]", "[2001:db8:0:0:1:0:0:1]", "[2001:db8:0:1:1:1:1:1]", "[2001:0:0:1:0:0:0:1]", "[0:0:1:0:0:0:0:0]", "[1:2:3:4:5:6:0:0]",
            "[1::3:4:5:6:7:8]", "[::2:3:4:5:6:7:8]", "[1:2:3:4:5:6:7::]",
            "[::127.0.0.1]", "[::ffff:127.0.0.1]", "[1:2:3:4:5:6:255.255.255.255]", "[::1.2.3.0]", "[::1]:8080", "[::1]:80"
        ]);
    }

    noAddresses() {
        return hosts([
            "[]", "[:]", "[:::]", "[::::]", "[1:::2]", "[::1::]", "[1::2::3]", "[1]", "[1:2:3:4:5:6:7]", "[1:2:3:4:5:6:7:8:9]", "[1:2:3:4:5:6:7:8::]",
            "[::1:2:3:4:5:6:7:8]", "[1::2:3:4:5:6:7:8]", "[:1:2:3:4:5:6:7:8]", "[1:2:3:4:5:6:7:]", "[12345::]", "[g::]", "[::-1]", "[:: 1]",
            "[1.2.3.4]", "[::1.2.3]", "[::1.2.3.4.5]", "[::1.2.3.256]", "[::1.2.3.04]", "[::1.2.3.]", "[::1..3.4]", "[::.1.2.3]", "[::1.2.3.4:5]",
            "[::1.2.3.a]", "[1:2:3:4:5:6:7:1.2.3.4]", "[1.2.3.4::]", "[::%31]", "[::1%25eth0]", "[::1", "::1]", "[::1]a", "a[::1]", "[[::1]]"
        ]);
    }

    // the names a special scheme takes, once what is percent-encoded is read and IDNA has mapped the rest
    names() {
        return hosts([
            "EX%41MPLE.com", "a_b", "a-.b", "a~b", "a!$&'()*+,;=b", "a\"b", "a`b", "a{b}", "b%C3%BCcher.de", "bücher.de", "%EF%BC%A1.com", "ａ.com",
            "a\u0001b", "a%01b", "a%1Fb", "a\u007fb", "a%7Fb", "a%7fb", "a%00b", "a%20b", "a b", "a%23b", "a%25b", "a%", "%zz", "a%2Fb", "a%3Ab", "a%3Cb",
            "a<b", "a>b", "a%3Fb", "a%40b", "a%5Bb", "a%5Cb", "a]b", "a^b", "a%5Eb", "a|b", "a%7Cb", "a％01b", "ü%01", "ü%7F", "a%09b", "a%0Ab",
            "127.1", "0x7F.1", "%31%32%37.1", "1.2.3.4.", "1.2.3.08", "1.2.3.4.5", "1..2", "256.1.1.1", "4294967296", "a.1", "a.0x", "1.a"
        ]);
    }

    // any other scheme keeps the host as it is written, and percent-encodes what is not ASCII
    otherSchemes() {
        return hosts([
            "A.b", "a%01b", "a%zz", "a\u0001b", "a\u007fb", "é", "a b", "a<b", "a>b", "a^b", "a|b", "a]b", "a[b", "a\\b", "127.1", "1.2.3.4.5",
            "[0:0::1]", "[::FFFF:1.2.3.4]", "[1.2.3.4]", "[::::]", "[::1]:80"
        ], "foo://");
    }

    // a host that is assigned is read in the same way, and one that is refused leaves the URL as it was
    assigned() {
        const given = ["[0:0::1]", "[::ffff:1.2.3.4]:81", "[::::]", "[1.2.3.4]", "[::1", "a%01b", "a%7Fb", "a%2Db", "127.1", "a.1"];
        const assigned = (start, member) => given.map((value) => {
            const url = new URL(start);
            url[member] = value;
            return url.href;
        });
        return JSON.stringify([
            assigned("http://h/p", "host"), assigned("http://h/p", "hostname"), assigned("foo://h/p", "host"), assigned("foo://h/p", "hostname")
        ]);
    }

    // and so do canParse, parse and a reference that names a host of its own
    everywhere() {
        const given = ["[0:0::1]", "[::::]", "a%01b", "ok"];
        return JSON.stringify({
            canParse: given.map((name) => URL.canParse("//" + name, "https://base/")),
            parse: given.map((name) => URL.parse("http://" + name)?.href ?? null),
            relative: given.map((name) => URL.parse("//" + name + "/x", "https://base/a")?.href ?? null),
            file: given.map((name) => URL.parse("file://" + name + "/x")?.href ?? null),
            origin: new URL("https://[0:0:0:0:0:0:0:1]:8443/").origin
        });
    }
}
