#ifndef OPENFYT_CALL_POLICY_H
#define OPENFYT_CALL_POLICY_H

/* Measured Thumb-1 call sites. Inlining can eliminate register spills and
 * address literals. Keep the existing call boundaries on other compilers. */
#if defined(__clang__) && defined(__ARM_ARCH_6M__)
#define CLANG_INLINE __attribute__((always_inline))
#define CLANG_INLINE_OR_APART CLANG_INLINE
#define CLANG_NOINLINE __attribute__((noinline))
#else
#define CLANG_INLINE
#define CLANG_NOINLINE
#if defined(__GNUC__)
#define CLANG_INLINE_OR_APART __attribute__((noinline))
#else
#define CLANG_INLINE_OR_APART
#endif
#endif

/* Keep the original declarations for every other build. */
#if defined(OPENFYT_STOCK_SIZE) && defined(__clang__)
#define STOCK_CLANG_APART(original) static __attribute__((noinline))
#else
#define STOCK_CLANG_APART(original) original
#endif
#if defined(OPENFYT_STOCK_SIZE) && defined(__clang__)
#define STOCK_CLANG_INLINE(original) static inline __attribute__((always_inline))
#else
#define STOCK_CLANG_INLINE(original) original
#endif
#if defined(OPENFYT_STOCK_SIZE) && !defined(__clang__)
#define STOCK_GCC_APART(original) static __attribute__((noinline))
#else
#define STOCK_GCC_APART(original) original
#endif
#if defined(OPENFYT_STOCK_SIZE) && !defined(__clang__)
#define STOCK_GCC_INLINE(original) static inline __attribute__((always_inline))
#else
#define STOCK_GCC_INLINE(original) original
#endif
#if defined(OPENFYT_STOCK_SIZE)
#define STOCK_INLINE(original) static inline __attribute__((always_inline))
#else
#define STOCK_INLINE(original) original
#endif
#endif
