# Reproducible builds. R8 9.5.x has a race in argument propagation: from one run to the next it
# types the last parameter of kotlinx.coroutines' emitAbort (behind Flow.take) as the declared
# Continuation or as ContinuationImpl, which changes classes.dex and baseline.prof. Keeping both
# methods (no allowoptimization) leaves their signatures as declared; R8 may still rename or drop
# them. Fixed upstream in R8 9.6 (commit 953faf495b): remove once AGP bundles an R8 with the fix.
-keepclassmembers,allowshrinking,allowobfuscation class kotlinx.coroutines.flow.FlowKt__LimitKt {
  private static java.lang.Object emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector, java.lang.Object, java.lang.Object, kotlin.coroutines.Continuation);
  public static java.lang.Object access$emitAbort$FlowKt__LimitKt(kotlinx.coroutines.flow.FlowCollector, java.lang.Object, java.lang.Object, kotlin.coroutines.Continuation);
}
