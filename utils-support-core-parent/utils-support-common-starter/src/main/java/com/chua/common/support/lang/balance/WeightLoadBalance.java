package com.chua.common.support.lang.balance;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.CollectionUtils;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;


/**
 * 加权随机负载均衡器。
 * <p>按节点权重构造概率区间后随机抽样，被选中的节点权重衰减以避免热点命中。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("weight")
public class WeightLoadBalance implements LoadBalance {

 /**
  * 权重衰减系数
  */
 private static final double WEIGHT_DECAY_FACTOR = 2.0;

 /**
  * 节点列表
  */
 private final List<Node> nodes;

 /**
  * 默认构造，初始化空节点列表。
  */
 public WeightLoadBalance() {
 this(Wraps.list());
 }

 /**
  * 使用给定节点列表构造。
  *
  * @param nodes 节点列表，为 null 时使用空列表
  */
 public WeightLoadBalance(List<Node> nodes) {
 this.nodes = nodes == null ? Wraps.list() : nodes;
 }

 /**
  * 选择Node
  */
 @Override
 public Node selectNode() {
 if (CollectionUtils.isEmpty(nodes)) {
 return null;
 }
 double total = 0;
 for (Node node : nodes) {
 total += node.getWeight();
 }
 if (total <= 0) {
 return nodes.get(0);
 }
 // 单次遍历按权重区间命中，零数组分配（原实现每次分配 double[] 并二分查找）
 double cursor = ThreadLocalRandom.current().nextDouble(total);
 for (Node node : nodes) {
 cursor -= node.getWeight();
 if (cursor < 0) {
 node.setWeight(node.getWeight() / WEIGHT_DECAY_FACTOR);
 return node;
 }
 }
 Node last = nodes.get(nodes.size() - 1);
 last.setWeight(last.getWeight() / WEIGHT_DECAY_FACTOR);
 return last;
 }

 /**
  * 创建
  */
 @Override
 public LoadBalance create() {
 return new WeightLoadBalance(nodes);
 }

 /**
  * Clear
  */
 @Override
 public LoadBalance clear() {
 nodes.clear();
 return this;
 }

 /**
  * 添加Node
  */
 @Override
 public LoadBalance addNode(Node node) {
 if (node != null) {
 nodes.add(node);
 }
 return this;
 }

 /**
  * 选择
  */
 @Override
 public <T> T select(List<T> values) {
 if (CollectionUtils.isEmpty(values)) {
 return null;
 }
 Node node = selectNode();
 if (null == node) {
 return null;
 }
 int index = nodes.indexOf(node);
 if (index < 0 || index >= values.size()) {
 return values.getFirst();
 }
 return values.get(index);
 }
}
