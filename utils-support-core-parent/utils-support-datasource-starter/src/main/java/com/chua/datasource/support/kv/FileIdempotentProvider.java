package com.chua.datasource.support.kv;

import com.chua.common.support.task.idempotent.DefaultIdempotentProvider;

import java.io.File;

/**
 * 基于文件的幂等提供者：底层为 {@link FileKvEngine}。
 *
 * <p>与 {@code KvIdempotentProvider}（common 层，{@code kv")} 同定位：本类只是把
 * {@code FileKvEngine} 接到幂等契约的薄壳，抢占/完成/释放语义全部由
 * {@link DefaultIdempotentProvider} 实现。FileKvEngine 进程内单锁 CAS 原子抢占、
 * 整表落盘，重启后 DONE 状态仍可回读；跨进程并发写不做锁（FileEngine 单写者同口径）。
 * FileKvEngine 不支持 TTL（落盘仅 key=value，不存过期时间），幂等记录不过期、
 * 长期保留的 DONE 键不会自清理，文件会随键量增长——适量业务键可接受，
 * 大量幂等键请选 jdbc/redis 模式。</p>
 *
 * <p>SPI 名 {@code file}，索引在本模块
 * {@code META-INF/extensions/com.chua.common.support.task.idempotent.IdempotentProvider}，
 * 宿主装配 datasource-starter 后按名可取；未装配时 {@code getExtension("file")} 返回 null，
 * 与 {@code kv} 模式缺少 KvEngine 时同口径，不静默降级。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class FileIdempotentProvider extends DefaultIdempotentProvider {

    /**
     * 无参构造：FileKvEngine 取默认文件（{@code -Dkv.file.path} 或 {@code ~/.chua/kv/file-kv.tsv}）。
     * 供 SPI 按名取用。
     */
    public FileIdempotentProvider() {
        super("file");
        kv(new FileKvEngine());
    }

    /**
     * 指定文件构造：编程装配与测试用。
     *
     * @param file 幂等状态落盘文件
     */
    public FileIdempotentProvider(File file) {
        super("file");
        kv(new FileKvEngine(file));
    }
}
