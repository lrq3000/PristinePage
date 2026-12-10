package app.pristinepage.image.provider

import app.pristinepage.core.recipe.GcdrNetGc

/** Pinned identities for the two privately acquired Sdcb GC/DR graph files. */
internal object GcdrNetModels {
    val GC = ModelAssetSpec(GcdrNetGc.ASSET_ID, 1, GcdrNetGc.ASSET_BYTES, GcdrNetGc.ASSET_SHA256, null)

    /** The DR graph ships with the publication bundle but is not selected by the protected GC product path. */
    val DR = ModelAssetSpec(
        "gcdrnet-drnet", 1, 16_015_066L,
        "98be60c14440ac7ea1a422de2e0b1edd9bb6b9a6060d57f22a96edaf19849b94", null,
    )
}
