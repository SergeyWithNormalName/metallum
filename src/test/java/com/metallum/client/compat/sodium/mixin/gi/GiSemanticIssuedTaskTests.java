package com.metallum.client.compat.sodium.mixin.gi;

import com.metallum.client.gi.semantic.GiSemanticSectionTask;
import com.metallum.client.gi.semantic.GiSemanticWorldToken;

/** Direct Java receipt contract; does not prove Mixin weaving into a Sodium task. */
public final class GiSemanticIssuedTaskTests {
    private static final class Receipt extends GiSemanticTaskMixin {}

    public static void main(String[] args) {
        var first = new GiSemanticSectionTask(new GiSemanticWorldToken(1, 2, 3, "minecraft:overworld"),
                4, 5, 6, 7, 8);
        var second = new GiSemanticSectionTask(first.world(), 4, 5, 6, 7, 9);
        var receipt = new Receipt();
        check(receipt.metallum$issuedGiSemanticTask() == null && receipt.metallum$claimGiSemanticTask() == null,
                "absent task cannot create an issued receipt");
        receipt.metallum$setGiSemanticTask(first);
        check(receipt.metallum$issuedGiSemanticTask() == first, "issued getter refers to exact setter record");
        check(receipt.metallum$claimGiSemanticTask() == first && receipt.metallum$claimGiSemanticTask() == null,
                "GI consumer remains one-use");
        check(receipt.metallum$issuedGiSemanticTask() == first, "same issued record survives consumption");
        try {
            receipt.metallum$setGiSemanticTask(second);
            throw new AssertionError("consumed task was rebound to another issued owner");
        } catch (IllegalStateException expected) {
            check(receipt.metallum$issuedGiSemanticTask() == first && receipt.metallum$claimGiSemanticTask() == null,
                    "rejected reassignment cannot alter issued association or restart GI consumption");
        }
        try {
            new Receipt().metallum$setGiSemanticTask(null);
            throw new AssertionError("null task creates a receipt");
        } catch (IllegalStateException expected) {
            // Original null assignment guard remains.
        }
        System.out.println("GI_ISSUED_TASK PASS immutable-after-claim/exact-record/one-use/null");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
