package app.pristinepage.data.repository

import app.pristinepage.core.pipeline.Recipe

/**
 * Stable orientation-relevant recipe state. Geometry covers output quarter turns, the detected/manual quad, crop and
 * curve controls. Appearance, denoise, detail and binary are deliberately excluded: a color/light edit is not proof
 * that the page orientation was reviewed.
 */
internal fun orientationSignature(recipe: Recipe): String = recipe.geometry.toString()
