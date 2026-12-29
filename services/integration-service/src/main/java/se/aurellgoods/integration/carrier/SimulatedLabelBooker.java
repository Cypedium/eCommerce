package se.aurellgoods.integration.carrier;

import java.security.SecureRandom;

/** Local stand-in for the carrier workflow and PostNord: a made-up tracking number and no links. */
public class SimulatedLabelBooker implements LabelBooker {

    private static final int NUMBERS = 1_000_000_000;

    private final SecureRandom random = new SecureRandom();

    @Override
    public Label book(byte[] request) {
        return new Label("PN%09dSE".formatted(random.nextInt(NUMBERS)), null, null);
    }
}
