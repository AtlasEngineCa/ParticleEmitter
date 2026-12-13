package net.worldseed.particleemitter.molang;

/** Thrown when a Molang expression cannot be parsed. */
public class MolangException extends RuntimeException {
    public MolangException(String message) {
        super(message);
    }

    public MolangException(String message, Throwable cause) {
        super(message, cause);
    }
}
