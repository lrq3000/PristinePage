package app.pristinepage.core

import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.AutomaticAppearance
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.AutomaticRecipeCodec
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.DenoiseRecipe
import app.pristinepage.core.recipe.DetailRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.SourceBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticRecipeCodecTest {
    private val binding = SourceBinding("a".repeat(64), PixelSize(121, 91), "srgb-v1")
    private fun recipe(appearance: AppearanceRecipe) = Recipe(geometry = GeometryRecipe.None(binding), appearance = appearance)

    @Test fun defaultsAreBoundedCanonicalAndRoundTripExactly() {
        val bytes = AutomaticRecipeCodec.encode(AutomaticRecipe.DEFAULT)
        assertTrue(String(bytes).contains("\"schemaVersion\":1"))
        assertTrue(String(bytes).contains("\"orientation\":\"EXIF_THEN_TEXT_LINES\""))
        assertTrue(String(bytes).contains("\"geometry\":\"CLASSICAL_EDGES\""))
        assertTrue(String(bytes).contains("\"kind\":\"paper_gain_v1\""))
        assertEquals(AutomaticRecipe.DEFAULT, AutomaticRecipeCodec.decode(bytes))
        assertArrayEquals(bytes, AutomaticRecipeCodec.encode(AutomaticRecipeCodec.decode(bytes)))
    }

    @Test fun classicalStageChoicesAndFinishingSurviveRoundTrip() {
        val value = AutomaticRecipe(
            orientation = AutomaticOrientationChoice.EXIF_ONLY,
            geometry = AutomaticGeometryChoice.WHOLE_IMAGE,
            appearance = AutomaticAppearance(
                selected = AppearanceRecipe.PaperShadowV1(strength = .7),
                fallback = AppearanceRecipe.DocumentColorV1(strength = .4),
                denoise = DenoiseRecipe.BilateralLumaV1(radiusPx = 2),
                detail = DetailRecipe.LumaDetail7V1(amount = .2),
                binary = BinaryRecipe.GrayscaleV1,
            ),
        )
        assertEquals(value, AutomaticRecipeCodec.decode(AutomaticRecipeCodec.encode(value)))
    }

    @Test fun providerAppearanceKeepsPreviousClassicalFallbackButAClassicalChoiceClearsIt() {
        val remembered = AutomaticRecipe.DEFAULT
            .rememberAppearance(recipe(AppearanceRecipe.DocumentColorV1(strength = .35)))
        assertEquals(AppearanceRecipe.DocumentColorV1(strength = .35), remembered.appearance.selected)
        assertEquals(null, remembered.appearance.fallback)

        val provider = AppearanceRecipe.ProviderAppearanceV1(
            providerId = "fixture-provider",
            contractVersion = 1,
            assetSha256 = "b".repeat(64),
            variantId = "fixture-variant",
            profileSha256 = "c".repeat(64),
            strength = .8,
        )
        val withProvider = remembered.rememberAppearance(recipe(provider))
        assertEquals(provider, withProvider.appearance.selected)
        assertEquals(AppearanceRecipe.DocumentColorV1(strength = .35), withProvider.appearance.fallback)

        val backToClassical = withProvider.rememberAppearance(recipe(AppearanceRecipe.PaperGainV1(strength = .5)))
        assertEquals(AppearanceRecipe.PaperGainV1(strength = .5), backToClassical.appearance.selected)
        assertEquals(null, backToClassical.appearance.fallback)
    }

    @Test fun methodChangesDoNotTouchUnrelatedStages() {
        val value = AutomaticRecipe.DEFAULT.withGeometry(AutomaticGeometryChoice.NEURAL_DOC_QUAD)
        assertEquals(AutomaticOrientationChoice.EXIF_THEN_TEXT_LINES, value.orientation)
        assertEquals(AutomaticGeometryChoice.NEURAL_DOC_QUAD, value.geometry)
        assertEquals(AutomaticRecipe.DEFAULT.appearance, value.appearance)
        assertNotEquals(AutomaticRecipe.DEFAULT, value)
    }

    @Test fun unknownVersionUnknownFieldsAndDuplicateFieldsReject() {
        val minimal = """{"schemaVersion":1,"orientation":"EXIF_ONLY","geometry":"WHOLE_IMAGE","appearance":{"selected":{"kind":"none_v1"},"fallback":null,"denoise":null,"detail":null,"binary":null}}"""
        assertEquals(AutomaticOrientationChoice.EXIF_ONLY, AutomaticRecipeCodec.decode(minimal.toByteArray()).orientation)
        val invalid = listOf(
            minimal.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
            minimal.dropLast(1) + ",\"unexpected\":true}",
            minimal.replace("\"geometry\":", "\"geometry\":\"WHOLE_IMAGE\",\"geometry\":"),
            minimal.replace("\"orientation\":", "\"orientation\":\"FUTURE\","),
        )
        for (json in invalid) assertThrows(IllegalArgumentException::class.java) { AutomaticRecipeCodec.decode(json.toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) {
            AutomaticRecipeCodec.decode(byteArrayOf(0xc3.toByte(), 0x28))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AutomaticRecipeCodec.decode(ByteArray(16385) { ' '.code.toByte() })
        }
    }
}
