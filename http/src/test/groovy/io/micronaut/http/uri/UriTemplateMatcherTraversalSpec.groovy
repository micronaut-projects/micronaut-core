package io.micronaut.http.uri

import spock.lang.Specification
import spock.lang.Unroll

class UriTemplateMatcherTraversalSpec extends Specification {

    @Unroll
    void "an encoded separator cannot make #uri escape #template"() {
        expect:
        !new UriTemplateMatcher(template).match(uri).isPresent()

        where:
        template                    | uri
        '/seg/{name}'               | '/seg/%2Fetc%2Fpasswd'
        '/seg/{name}'               | '/seg/%5Cetc'
        '/re/{name:[^/\\\\]+}'      | '/re/%2Fetc%2Fpasswd'
        '/mv/{a:.*}/{b:[^/]+}'      | '/mv/foo/..%2F..%2Fetc'
        '/seg/{name}'               | '/seg/a%2Fb'
        '/seg/{name}'               | '/seg/a%2fb'
        '/seg/{name}/x'             | '/seg/a%2Fb/x'
        '/two/{a}/{b}'              | '/two/a/b%2Fc'
        '/three/{a}/{b}/{c}'        | '/three/a/b/c%2Fd'
        '/re/{name:[^/\\\\]+}'      | '/re/a%2Fb'
        '/re/{name:[^/]+}/x'        | '/re/a%2Fb/x'
    }

    @Unroll
    void "#uri still binds to #template"() {
        expect:
        new UriTemplateMatcher(template).match(uri).get().variableValues == values

        where:
        template                    | uri                   | values
        '/seg/{name}'               | '/seg/a%5Cb'          | [name: 'a%5Cb']
        '/seg/{name}'               | '/seg/a%25b'          | [name: 'a%25b']
        '/re/{name:[^/]+}'          | '/re/a%5Cb'           | [name: 'a%5Cb']
        '/re/{name:.+}'             | '/re/a%2Fb'           | [name: 'a%2Fb']
        '/mv/{a:.*}/{b:[^/]+}'      | '/mv/foo%2Fbar/baz'   | [a: 'foo%2Fbar', b: 'baz']
        '/mv/{a:.*}/{b:[^/]+}'      | '/mv/foo/bar/baz'     | [a: 'foo/bar', b: 'baz']
        '/{id:[0-9]+}/part%2Fnumber' | '/42/part%2Fnumber' | [id: '42']
        '/{id}/part%2Fnumber'       | '/42/part%2Fnumber'   | [id: '42']
        '/two/{a}/{b}'              | '/two/x/y%5Cz'        | [a: 'x', b: 'y%5Cz']
        '/three/{a}/{b}/{c}'        | '/three/x/y/z%25'     | [a: 'x', b: 'y', c: 'z%25']
        '/four/{a}-{b}/{c}/{d}'     | '/four/w-x/y/z'       | [a: 'w', b: 'x', c: 'y', d: 'z']
        '/{a:[^/]+}/x%2Fy/{b:.+}'   | '/a/x%2Fy/b%2Fc'      | [a: 'a', b: 'b%2Fc']
    }
}
