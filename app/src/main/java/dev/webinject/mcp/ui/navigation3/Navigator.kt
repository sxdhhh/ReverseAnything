package dev.webinject.mcp.ui.navigation3

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import top.yukonga.miuix.kmp.nav.core.NavBackStack
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack

/**
 * 简单的导航封装：持有 back stack 并提供 push / replace / pop / popUntil。
 *
 * 与模板一致：miuix-nav 要求每个活跃 destination 有唯一 key，
 * 所以 [push] 会先查重（已在栈里就不重复加）。
 */
class Navigator(
    val backStack: NavBackStack,
) {

    /** Push 一个路由到栈顶。已在栈中则跳过（保持唯一）。 */
    fun push(key: NavKey) {
        if (key !in backStack) {
            backStack.add(key)
        }
    }

    /** 替换栈顶，或若已在栈中则 pop 回它。 */
    fun replace(key: NavKey) {
        if (key in backStack) {
            popUntil { it == key }
        } else if (backStack.isNotEmpty()) {
            backStack[backStack.lastIndex] = key
        } else {
            backStack.add(key)
        }
    }

    /** 清空栈后按给定 key 重建（保留非空根）。 */
    fun replaceAll(keys: List<NavKey>) {
        if (keys.isEmpty()) return
        val unique = keys.distinct()
        backStack.clear()
        backStack.addAll(unique)
    }

    /** 栈深 > 1 时弹出栈顶。 */
    fun pop() {
        if (backStack.size > 1) {
            backStack.removeLastOrNull()
        }
    }

    /** 弹出直到谓词匹配栈顶。 */
    fun popUntil(predicate: (NavKey) -> Boolean) {
        while (backStack.size > 1 && !predicate(backStack.last())) {
            backStack.removeAt(backStack.lastIndex)
        }
    }

    /** 当前栈顶。 */
    fun current(): NavKey? = backStack.lastOrNull()

    /** 栈的深度。 */
    fun backStackSize(): Int = backStack.size
}

/**
 * 创建 Navigator，从 [startRoute] 起步。
 */
@Composable
fun rememberNavigator(startRoute: Route): Navigator {
    val backStack = rememberNavBackStack<Route>(startRoute)
    return remember(backStack) { Navigator(backStack) }
}

/**
 * 访问当前 Navigator。必须由 MainActivity 在 [MiuixTheme] 内提供，
 * 否则直接 error（与模板一致）。
 */
val LocalNavigator = staticCompositionLocalOf<Navigator> {
    error("LocalNavigator not provided")
}