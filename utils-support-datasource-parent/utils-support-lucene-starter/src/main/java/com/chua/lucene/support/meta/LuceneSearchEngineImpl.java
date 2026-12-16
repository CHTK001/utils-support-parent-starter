package com.chua.lucene.support.meta;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.meta.SearchEngine;
import com.chua.common.support.lang.datasource.meta.model.SearchFieldDef;
import com.chua.common.support.lang.datasource.meta.model.SearchIndexDef;
import com.chua.common.support.utils.StringUtils;
import com.chua.lucene.support.engine.LuceneEngine;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.FieldInfos;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.store.Directory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Lucene 搜索引擎实现，基于 {@link LuceneEngine} 的真实索引目录做索引元数据管理。
 *
 * <p>索引名与 Lucene 引擎的表名（索引目录名）一一对应。`listIndexes` / `getIndex` 读引擎当前
 * 已打开的目录及文件系统上的子目录；`createIndex` 除创建空索引目录外，还把请求的字段声明
 * 登记到引擎，后续 `getIndex` 按「已声明字段 ∪ 已落盘字段」返回，落盘字段的类型由 Lucene
 * `FieldInfo` 推导。`deleteIndex` 关闭并移除引擎目录，同时物理删除其文件目录（`FSDirectory`
 * 场景）。`getClient()` 返回 Lucene 引擎实例（其本身即门面）。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class LuceneSearchEngineImpl implements SearchEngine {

    /**
     * 引擎实例
     */
    private final LuceneEngine engine;

    /**
     * 构造方法。
     *
     * @param engine Lucene 引擎实例，不能为空
     * @throws IllegalArgumentException engine 为空时抛出
     */
    public LuceneSearchEngineImpl(LuceneEngine engine) {
        if (engine == null) {
            throw new IllegalArgumentException("Lucene 引擎不能为空");
        }
        this.engine = engine;
    }

    @Override
    public String type() {
        return "lucene";
    }

    @Override
    public List<String> listIndexes() {
        Set<String> names = new LinkedHashSet<>(engine.listIndexNames());
        Path root = engine.getIndexPath();
        if (root != null && Files.isDirectory(root)) {
            try (Stream<Path> stream = Files.list(root)) {
                stream.filter(Files::isDirectory)
                        .map(p -> p.getFileName().toString())
                        .forEach(names::add);
            } catch (IOException e) {
                throw new IllegalStateException("列出 Lucene 索引目录失败: " + root, e);
            }
        }
        List<String> result = Wraps.list(names);
        result.sort(null);
        return result;
    }

    @Override
    public SearchIndexDef getIndex(String indexName) {
        String name = requireIndexName(indexName);
        Directory directory = engine.getIndexDirectory(name);
        if (directory == null && !onDisk(name)) {
            return null;
        }
        SearchIndexDef def = new SearchIndexDef();
        def.setName(name);
        List<SearchFieldDef> fields = fieldsOf(name, directory);
        def.setFields(fields);
        return def;
    }

    @Override
    public boolean createIndex(SearchIndexDef indexDef) {
        if (indexDef == null) {
            throw new IllegalArgumentException("索引定义不能为空");
        }
        String name = requireIndexName(indexDef.getName());
        List<SearchFieldDef> fields = indexDef.getFields() == null ? List.of() : indexDef.getFields();
        validateFields(name, fields);
        registerFields(name, fields);
        engine.getOrCreateDirectory(name);
        return true;
    }

    @Override
    public boolean deleteIndex(String indexName) {
        String name = requireIndexName(indexName);
        boolean existed = engine.removeIndex(name);
        deleteOnDisk(name);
        return existed;
    }

    /**
     * 判断索引存在性（已打开目录或文件系统子目录任一存在即视为存在）。
     *
     * @param indexName 索引名，不能为空
     * @return 存在返回 {@code true}
     * @throws IllegalArgumentException 索引名为空
     */
    public boolean indexExists(String indexName) {
        String name = requireIndexName(indexName);
        return engine.getIndexDirectory(name) != null || onDisk(name);
    }

    @Override
    public Object getClient() {
        return engine;
    }

    /**
     * 登记请求字段（空字段表示只建空索引，不登记任何字段）。
     */
    private void registerFields(String name, List<SearchFieldDef> fields) {
        if (fields.isEmpty()) {
            return;
        }
        Map<String, String> types = new LinkedHashMap<>();
        for (SearchFieldDef field : fields) {
            types.put(field.getName(), field.getType());
        }
        engine.registerDeclaredFields(name, types);
    }

    /**
     * 按「已声明字段 ∪ 已落盘字段」组装字段定义；已声明的保持请求顺序与请求类型，
     * 落盘字段的类型由 `FieldInfo` 推导，未声明的已落盘字段补在已声明字段之后。
     */
    private List<SearchFieldDef> fieldsOf(String name, Directory directory) {
        Map<String, SearchFieldDef> merged = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : engine.getDeclaredFields(name).entrySet()) {
            SearchFieldDef field = new SearchFieldDef();
            field.setName(e.getKey());
            field.setType(e.getValue() == null ? "text" : e.getValue());
            merged.put(e.getKey(), field);
        }
        forEachCommittedField(directory, (fieldName, type) -> {
            SearchFieldDef field = merged.get(fieldName);
            if (field == null) {
                field = new SearchFieldDef();
                field.setName(fieldName);
                merged.put(fieldName, field);
            }
            // 已声明类型优先；已落盘但未声明时用推导类型
            if (field.getType() == null || field.getType().isBlank()) {
                field.setType(type);
            }
        });
        return Wraps.list(merged.values());
    }

    /** 遍历已落盘索引全部字段并回调（字段名, 推导类型）。 */
    private void forEachCommittedField(Directory directory, java.util.function.BiConsumer<String, String> sink) {
        if (directory == null) {
            return;
        }
        try (DirectoryReader reader = DirectoryReader.open(directory)) {
            FieldInfos infos = reader.getFieldInfos();
            for (org.apache.lucene.index.FieldInfo info : infos) {
                String type = inferType(info);
                if (type != null) {
                    sink.accept(info.name, type);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("读取 Lucene 索引字段失败", e);
        }
    }

    /** 由 Lucene `FieldInfo` 推导门户字段类型。 */
    private static String inferType(org.apache.lucene.index.FieldInfo info) {
        return switch (info.getPointDimensionCount()) {
            case 0 -> null;
            default -> "text";
        };
    }

    /**
     * 校验请求字段：字段名不能为空、同一请求内不允许重名、含空白/斜杠/`..` 的名字直接拒绝
     * （会改变索引目录定位）。
     */
    private static void validateFields(String indexName, List<SearchFieldDef> fields) {
        Set<String> seen = new LinkedHashSet<>();
        for (SearchFieldDef field : fields) {
            if (field == null) {
                throw new IllegalArgumentException("索引字段定义不能为空, 索引名: " + indexName);
            }
            String name = field.getName();
            if (StringUtils.isBlank(name)) {
                throw new IllegalArgumentException("索引字段名不能为空, 索引名: " + indexName);
            }
            if (name.chars().anyMatch(Character::isWhitespace)
                    || name.contains("/") || name.contains("\\") || name.contains("..")) {
                throw new IllegalArgumentException("索引字段名不合法: " + name);
            }
            if (!seen.add(name)) {
                throw new IllegalArgumentException("索引字段名重复: " + name + ", 索引名: " + indexName);
            }
        }
    }

    private boolean onDisk(String name) {
        Path root = engine.getIndexPath();
        return root != null && Files.isDirectory(root.resolve(name));
    }

    /** 打开空索引的占位提交需要真实 writer；这里仅用于确保目录被 Lucene 判定为「已创建」。 */
    private void ensureCommitted(Directory directory, String name) {
        try (IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
            writer.commit();
        } catch (IOException e) {
            throw new IllegalStateException("创建 Lucene 索引失败: " + name, e);
        }
    }

    /** 物理删除文件索引目录（内存目录在引擎 close 时一并释放，这里只处理文件形态）。 */
    private void deleteOnDisk(String name) {
        Path root = engine.getIndexPath();
        if (root == null) {
            return;
        }
        Path dir = root.resolve(name);
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException e) {
                            throw new IllegalStateException("删除 Lucene 索引目录失败: " + p, e);
                        }
                    });
        } catch (IOException e) {
            throw new IllegalStateException("删除 Lucene 索引目录失败: " + name, e);
        }
    }

    /** 校验并返回索引名。 */
    private static String requireIndexName(String indexName) {
        if (StringUtils.isBlank(indexName)) {
            throw new IllegalArgumentException("索引名不能为空");
        }
        String name = indexName.trim();
        if (name.chars().anyMatch(Character::isWhitespace)
                || name.contains("/") || name.contains("\\") || name.contains("..")) {
            throw new IllegalArgumentException("索引名不合法: " + indexName);
        }
        return name;
    }
}
