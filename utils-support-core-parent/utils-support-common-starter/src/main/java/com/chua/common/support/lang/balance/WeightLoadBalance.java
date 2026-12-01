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
  * 当前权重总和（bits 编码，选择时 O(1) 读取并按衰减 CAS 更新，省去每次求和遍历）
  */
 private final java.util.concurrent.atomic.AtomicLong totalWeightBits = new java.util.concurrent.atomic.AtomicLong();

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
 double total = 0;
 for (Node node : this.nodes) {
 total += node.getWeight();
 }
 totalWeightBits.set(Double.doubleToRawLongBits(total));
 }

 /**
  * 选择Node
  */
 @Override
 public Node selectNode() {
 if (CollectionUtils.isEmpty(nodes)) {
 return null;
 }
 double total = Double.longBitsToDouble(totalWeightBits.get());
 if (total <= 0) {
 return nodes.get(0);
 }
 // 单次遍历按权重区间命中（总量 O(1) 读取；命中后按衰减量 CAS 更新总量）
 double cursor = ThreadLocalRandom.current().nextDouble(total);
 for (Node node : nodes) {
 cursor -= node.getWeight();
 if (cursor < 0) {
 double decayed = node.getWeight() / WEIGHT_DECAY_FACTOR;
 node.setWeight(decayed);
 updateTotal(-decayed);
 return node;
 }
 }
 Node last = nodes.get(nodes.size() - 1);
 double decayed = last.getWeight() / WEIGHT_DECAY_FACTOR;
 last.setWeight(decayed);
 updateTotal(-decayed);
 return last;
 }

 /**
  * 按增量更新权重总和（CAS 重试）。
  *
  * @param delta 增量（负值为衰减）
  */
 private void updateTotal(double delta) {
 totalWeightBits.updateAndGet(bits -> {
 double next = Double.longBitsToDouble(bits) + delta;
 return Double.doubleToRawLongBits(Math.max(0D, next));
 });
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
 totalWeightBits.set(0L);
 return this;
 }

 /**
  * 添加Node
  */
 @Override
 public LoadBalance addNode(Node node) {
 if (node != null) {
 nodes.add(node);
 updateTotal(node.getWeight());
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
