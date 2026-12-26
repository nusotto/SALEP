//! Sums that a processor works out several at a time.
//!
//! Adding up in one long row means waiting for every sum before the next. The compiler keeps to that
//! row, as another order rounds differently. So whoever adds up much keeps several sums side by side,
//! its lanes. In the end they are added to one another, and one by one: anything cleverer has made
//! the compiler split the lanes in two, which ARM takes longer for.

/// `sum + a * b`, for one lane. ARM has one instruction for it. Where there is none it would take far longer to do
/// it in one go, so it is done in two there.
#[inline(always)]
pub fn add_product(sum: f32, a: f32, b: f32) -> f32 {
    if cfg!(target_arch = "aarch64") {
        a.mul_add(b, sum)
    } else {
        sum + a * b
    }
}
