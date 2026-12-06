package app.pristinepage.data;

import app.pristinepage.image.decode.ImageAllocationBudget;
import app.pristinepage.image.provider.NeuralPageDetection;
import java.nio.file.Path;

/** Substitute only the private directory, supported ABI and CPU runtime discovery; installation, hashing and both production admission methods stay real. */
final class UvDocHostPlatform {
    static NeuralPageDetection service(Path models, ImageAllocationBudget budget) {
        return new NeuralPageDetection(() -> models, budget, () -> true, () -> true);
    }
}
