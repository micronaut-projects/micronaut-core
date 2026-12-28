package io.micronaut.http.netty.channel

import io.netty.channel.uring.IoUring
import io.netty.channel.uring.IoUringDomainSocketChannel
import io.netty.channel.uring.IoUringServerDomainSocketChannel
import spock.lang.Requires
import spock.lang.Specification

/**
 * The io_uring factory maps the UNIX domain socket channel types to io_uring channels.
 */
class IoUringEventLoopGroupFactorySpec extends Specification {

    def factory = new IoUringEventLoopGroupFactory()

    def 'channelClass maps #type'(NettyChannelType type, Class<?> expected) {
        expect:
        factory.channelClass(type) == expected
        factory.channelClass(type, null) == expected

        where:
        type                                  | expected
        NettyChannelType.DOMAIN_SOCKET        | IoUringDomainSocketChannel
        NettyChannelType.DOMAIN_SERVER_SOCKET | IoUringServerDomainSocketChannel
    }

    @Requires({ IoUring.isAvailable() })
    def 'channelInstance creates #type'(NettyChannelType type, Class<?> expected) {
        when:
        def channel = factory.channelInstance(type, null)

        then:
        expected.isInstance(channel)

        cleanup:
        channel?.unsafe()?.closeForcibly()

        where:
        type                                  | expected
        NettyChannelType.DOMAIN_SOCKET        | IoUringDomainSocketChannel
        NettyChannelType.DOMAIN_SERVER_SOCKET | IoUringServerDomainSocketChannel
    }
}
