package com.summit.core.model;

import com.summit.core.conf.ModelConfig;
import com.summit.core.model.command.ModelCommand;

import java.util.function.Supplier;

/**
 * The one entry point that turns a model configuration into an invoker.
 *
 * <p>Routing takes two independent facts. The configuration states the wire protocol and the
 * command states what it produces; neither is derived from the other, so an endpoint family that
 * serves text, images and speech is reachable without naming a capability anywhere. The command
 * class itself is the routing key: {@code ModelChatCommand.class} says everything the gateway needs
 * to know about the invocation, at compile time and with no registry of names.</p>
 *
 * <p>Two exits share that routing. A multi-turn loop borrows the invoker and drives the attempts
 * itself, so it passes the supplier its runtime already owns. A single call asks the gateway to
 * perform one invocation, and still passes a supplier: a retry must rebuild the command to mint a
 * new attempt identity, which a single immutable instance could not do.</p>
 */
public interface ModelGateway {

    /**
     * Routes and assembles, without invoking anything.
     *
     * @param config      the configuration of the model to drive
     * @param commandType what the caller is about to produce
     * @return the invoker for that configuration and command
     * @throws com.summit.core.exception.NoSuchModelProviderException when the protocol is not
     *                                                                 registered, or serves no model
     *                                                                 that can drive this command
     * @throws IllegalArgumentException when the configuration states no protocol, which is the one
     *                                  fact routing cannot do without
     */
    <CF extends ModelConfig, R, C extends ModelCommand<CF, R>> ModelInvoker<C, R> invoker(CF config,
                                                                                        Class<C> commandType);

    /**
     * Routes, assembles and performs exactly one invocation.
     *
     * @param config      the configuration of the model to drive
     * @param commandType what this invocation produces
     * @param command     rebuilds the command per attempt; the supplier is called once per attempt
     * @return what the capability produced
     * @throws Exception whatever the invoker's own retry loop reports
     */
    <CF extends ModelConfig, R, C extends ModelCommand<CF, R>> R invoke(CF config,
                                                                       Class<C> commandType,
                                                                       Supplier<C> command) throws Exception;

    /**
     * Whether this gateway can drive that command over that protocol, for configuration validation.
     *
     * <p>Deliberately not a precondition of {@link #invoker}: a caller that invokes describes the
     * failure better than a boolean check can, and asking twice would turn one routing decision into
     * two sources of truth.</p>
     */
    boolean supports(ModelProtocol protocol, Class<? extends ModelCommand<?, ?>> commandType);
}
