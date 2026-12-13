package com.summit.core.model;

import com.summit.core.conf.ModelConfig;
import com.summit.core.model.command.ModelCommand;

/**
 * Binds one command type to the runtime invoker that drives its model interface.
 *
 * <p>The execution axis knows nothing about protocols: a binding answers "how does this command
 * drive a {@code ChatModel}" regardless of whether that model speaks OpenAI or Anthropic. Adding a
 * command to an existing model interface is therefore one new binding, and every protocol that
 * already serves that interface gains it without being touched.</p>
 *
 * @param <CF> the configuration family the command needs
 * @param <T>  the model interface the command drives
 * @param <C>  the command
 * @param <R>  what the command produces
 */
public interface ModelInvokerBinding<CF extends ModelConfig, T extends Model, C extends ModelCommand<CF, R>, R> {

    /** The command this binding drives; the gateway's routing key on the execution axis. */
    Class<C> commandType();

    /** The model interface the invoker needs from the transport axis. */
    Class<T> modelType();

    /** The configuration family this command reads, checked against the provider at startup. */
    Class<CF> configType();

    /**
     * Wraps a freshly built model with the invocation mechanics every capability shares: retries,
     * interruption, usage settlement and attempt identity.
     *
     * <p>The configuration is deliberately absent: it was consumed when the model was built, and no
     * invoker reads it afterwards.</p>
     */
    ModelInvoker<C, R> bind(T model);
}
