package dev.lomio.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class OnboardingTest {
  private val sizes = listOf(806L, 1_107L, 1_921L, 2_370L)

  @Test
  fun picksTheLargestModelThatFits() {
    assertEquals(2, Onboarding.recommend(sizes, listOf(Fit.FITS, Fit.FITS, Fit.FITS, Fit.TIGHT)))
    assertEquals(3, Onboarding.recommend(sizes, List(4) { Fit.FITS }))
  }

  @Test
  fun fallsBackToTheSmallestTightThenTheSmallest() {
    assertEquals(1, Onboarding.recommend(sizes, listOf(Fit.WONT_FIT, Fit.TIGHT, Fit.TIGHT, Fit.WONT_FIT)))
    assertEquals(0, Onboarding.recommend(sizes, List(4) { Fit.WONT_FIT }))
    assertEquals(0, Onboarding.recommend(sizes, List(4) { null }))
    assertEquals(-1, Onboarding.recommend(emptyList(), emptyList()))
  }

  @Test
  fun skipsAnIneligibleOptionAtEveryStep() {
    val third = listOf(true, true, false, true)
    // The largest that fits is the ineligible one, so the next largest wins.
    assertEquals(1, Onboarding.recommend(sizes, listOf(Fit.FITS, Fit.FITS, Fit.FITS, Fit.TIGHT), third))
    // Smallest tight: the ineligible first option is passed over.
    assertEquals(1, Onboarding.recommend(sizes, List(4) { Fit.TIGHT }, listOf(false, true, true, true)))
    // Nothing fits: the smallest eligible option.
    assertEquals(1, Onboarding.recommend(sizes, List(4) { Fit.WONT_FIT }, listOf(false, true, true, true)))
    // An eligible TIGHT option beats an ineligible one that fits.
    assertEquals(3, Onboarding.recommend(sizes, listOf(Fit.WONT_FIT, Fit.WONT_FIT, Fit.FITS, Fit.TIGHT), third))
  }

  @Test
  fun stillPicksSomethingWhenNoOptionIsEligible() {
    assertEquals(3, Onboarding.recommend(sizes, List(4) { Fit.FITS }, List(4) { false }))
    assertEquals(-1, Onboarding.recommend(emptyList(), emptyList(), emptyList()))
  }

  @Test
  fun ramIsShownInMarketingSizes() {
    val gib = 1024L * 1024 * 1024
    assertEquals(8, Onboarding.ramGb((7.6 * gib).toLong()))
    assertEquals(12, Onboarding.ramGb((11.2 * gib).toLong()))
    assertEquals(6, Onboarding.ramGb((5.5 * gib).toLong()))
    assertEquals(4, Onboarding.ramGb((3.7 * gib).toLong()))
  }
}
