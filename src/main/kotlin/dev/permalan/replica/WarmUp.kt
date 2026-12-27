// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.replica

import dev.permalan.PermaLan
import io.netty.bootstrap.ServerBootstrap
import io.netty.channel.Channel
import io.netty.channel.ChannelInitializer
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.channel.socket.nio.NioServerSocketChannel
import java.net.InetAddress

/**
 * A game that has only been a guest has never let anybody in. The first time, everything needed for that is loaded in
 * the very moment in which the player goes to the new world, so it is done once before.
 */
object WarmUp {
    private var done = false

    @Synchronized
    fun run() {
        if (done) return
        done = true
        try {
            @Suppress("DEPRECATION")
            val group = NioEventLoopGroup(1)
            try {
                ServerBootstrap().channel(NioServerSocketChannel::class.java).childHandler(object : ChannelInitializer<Channel>() {
                    override fun initChannel(channel: Channel) = Unit
                }).group(group).localAddress(InetAddress.getLoopbackAddress(), 0).bind().syncUninterruptibly().channel().close().syncUninterruptibly()
            } finally {
                group.shutdownGracefully()
            }
            for (name in listOf("dev.permalan.host.ServerStallWatch", "dev.permalan.host.HostSession", "dev.permalan.host.LiveWorldCopy", "dev.permalan.handoff.HandoffHost")) {
                Class.forName(name, true, javaClass.classLoader)
            }
        } catch (e: Throwable) {
            PermaLan.LOG.info("Replica: nothing loaded ahead for the guests: {}", e.toString())
        }
    }
}
