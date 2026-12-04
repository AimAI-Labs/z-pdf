/**
 * 签章冻结编排、持久状态机、外部签章平台适配与验签模块。
 * 禁止在数据库事务内调用外部签章平台，不得将平台成功等同于验签通过。
 */
package io.github.aimailabs.zpdf.signing;
