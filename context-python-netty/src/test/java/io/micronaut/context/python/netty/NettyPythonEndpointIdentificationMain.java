package io.micronaut.context.python.netty;

import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.util.SelfSignedCertificate;

import java.util.Map;

/**
 * Prints the endpoint identification of the TLS clients of {@link NettyPythonEventLoopSupport}, for
 * a test that runs it in a JVM where Netty's default endpoint verification is off.
 */
public final class NettyPythonEndpointIdentificationMain {

    private NettyPythonEndpointIdentificationMain() {
    }

    public static void main(String[] args) throws Exception {
        SelfSignedCertificate certificate = new SelfSignedCertificate("localhost");
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            NettyPythonEventLoopSupport support = new NettyPythonEventLoopSupport();
            String nettyDefault = SslContextBuilder.forClient().build()
                .newHandler(channel.alloc(), "localhost", 443).engine().getSSLParameters().getEndpointIdentificationAlgorithm();
            String verified = String.join(",",
                endpointIdentification(support, channel, Boolean.TRUE),
                endpointIdentification(support, channel, Map.of("cafile", certificate.certificate().getAbsolutePath())),
                endpointIdentification(support, channel, Map.of()));
            System.out.println("netty-default=" + nettyDefault + " verified=" + verified);
        } finally {
            channel.finishAndReleaseAll();
            certificate.delete();
        }
    }

    private static String endpointIdentification(NettyPythonEventLoopSupport support, EmbeddedChannel channel, Object ssl) throws Exception {
        NettyPythonEventLoopSupport.TlsOptions options = support.tlsOptions(ssl, false, "localhost", 443, null, null);
        return String.valueOf(support.sslHandler(channel, options).engine().getSSLParameters().getEndpointIdentificationAlgorithm());
    }
}
