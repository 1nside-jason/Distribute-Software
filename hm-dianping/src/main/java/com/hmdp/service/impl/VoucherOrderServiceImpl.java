package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.aop.framework.AopContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.connection.stream.Record;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Service
@Slf4j
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    @Resource
    private ISeckillVoucherService iSeckillVoucherService;
    @Resource
    private RedisIdWorker redisIdWorker;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private RedissonClient redissonClient;


    private static final DefaultRedisScript<Long> SECKILL_SCRIPT;
    static {
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    private static final ExecutorService SECKILL_ORDER_EXECUTOR = Executors.newSingleThreadExecutor();

    private static final String QUEUE_NAME = "stream.orders";
    private static final String GROUP_NAME = "g1";

    @PostConstruct
    private void init(){
        // 自动创建 Stream 和消费者组（如果不存在）
        try {
            stringRedisTemplate.opsForStream().createGroup(QUEUE_NAME, ReadOffset.latest(), GROUP_NAME);
        } catch (Exception e) {
            // BUSYGROUP 说明消费者组已存在，忽略即可
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (!cause.getMessage().contains("BUSYGROUP")) {
                log.error("创建消费者组失败", e);
            }
        }
        SECKILL_ORDER_EXECUTOR.submit(new VocherOrderHandler());
    }

    @PreDestroy
    private void destroy(){
        SECKILL_ORDER_EXECUTOR.shutdownNow();
    }

    private class VocherOrderHandler implements Runnable{
        @Override
        public void run(){
            while(!Thread.currentThread().isInterrupted()){
                try {
//               1. 获取消息队列中的订单信息 XREADGROUP GROUP g1 c1 COUNT 1 BLOCK 2000 STREAMS streams.order >
                    List<MapRecord<String, Object, Object>> list = stringRedisTemplate.opsForStream().read(
                            Consumer.from(GROUP_NAME, "c1"),
                            StreamReadOptions.empty().count(1).block(Duration.ofSeconds(2)),
                            StreamOffset.create(QUEUE_NAME, ReadOffset.lastConsumed())
                    );

//                    2.判断消息获取是否成功
                    if(list == null || list.isEmpty()){
//                    2.1如果获取失败，说明没有消息，继续下一次循环
                        continue;
                    }
//                    解析消息中的订单信息
                    MapRecord<String, Object, Object> record = list.get(0);
                    Map<Object, Object> values = record.getValue();
                    VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(values, new VoucherOrder(), true);
//                    2.2如果获取成功，可以下单
                    handleVoucherOrder(voucherOrder);
//                    4.ACK确认
                    stringRedisTemplate.opsForStream().acknowledge(QUEUE_NAME, GROUP_NAME, record.getId());
                } catch (IllegalStateException e) {
                    // Redis连接工厂已停止，应用正在关闭，退出循环
                    break;
                } catch (Exception e) {
                    if (Thread.currentThread().isInterrupted()) {
                        break;
                    }
                    log.error("处理订单异常",e);
                    handlePendingList();
                }
            }
        }
        private void handlePendingList(){
            while(!Thread.currentThread().isInterrupted()){
                try {
//               1. 获取PendingList中的订单信息
                    List<MapRecord<String, Object, Object>> list = stringRedisTemplate.opsForStream().read(
                            Consumer.from(GROUP_NAME, "c1"),
                            StreamReadOptions.empty().count(1),
                            StreamOffset.create(QUEUE_NAME, ReadOffset.from("0"))
                    );

//                    2.判断消息获取是否成功
                    if(list == null || list.isEmpty()){
//                    2.1如果获取失败，说明PendingList没有异常消息，结束循环
                        break;
                    }
//                    解析消息中的订单信息
                    MapRecord<String, Object, Object> record = list.get(0);
                    Map<Object, Object> values = record.getValue();
                    VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(values, new VoucherOrder(), true);
//                    2.2如果获取成功，可以下单
                    handleVoucherOrder(voucherOrder);
//                    4.ACK确认
                    stringRedisTemplate.opsForStream().acknowledge(QUEUE_NAME, GROUP_NAME, record.getId());
                } catch (IllegalStateException e) {
                    break;
                } catch (Exception e) {
                    if (Thread.currentThread().isInterrupted()) {
                        break;
                    }
                    log.error("处理订单异常",e);
                    break;
                }
            }
        }

    }

//    private class VocherOrderHandler implements Runnable{
//        @Override
//        public void run(){
//            while(true){
//                try {
////                获取队列中的阻塞信息
//                    VoucherOrder voucherOrder = orderTasks.take();
////                创建订单
//                    handleVoucherOrder(voucherOrder);
//                } catch (Exception e) {
//                    log.error("处理订单异常",e);
//                }
//            }
//        }
//
//    }

    private void handleVoucherOrder(VoucherOrder voucherOrder){
//        1.获取用户
        Long userId = voucherOrder.getUserId();
        //        2.创建锁对象
        RLock lock = redissonClient.getLock("lock:order:" + userId);

//        3.  获取锁
        boolean isLocked = lock.tryLock();
//       4. 判断是否有获取成功
        if(!isLocked){
//            获取锁失败
            log.error("不允许重复下单");
            return ;
        }
        try {
            proxy.createVoucherOrder(voucherOrder);
        } catch (IllegalStateException e) {
            throw new RuntimeException(e);
        } finally {
            lock.unlock();
        }
    }

    private IVoucherOrderService proxy;
        @Override
    public Result seckillVoucher(Long voucherId) {
//            获取用户ID
        Long userId = UserHolder.getUser().getId();
//        获取订单id
        Long orderId = redisIdWorker.nextId("order");
//        1.执行Lua脚本
        Long result = stringRedisTemplate.execute(
                SECKILL_SCRIPT,
                Collections.emptyList(),
                voucherId.toString(),userId.toString(),String.valueOf(orderId)
        );
//        2.判断是否为0
        int r = result.intValue();
        if(r != 0) {
//        2.1不是0，代表没有购买资格
            return Result.fail( r == 1?"库存 不足":"异常 下单");
        }
//        3.获取代理对象
        proxy = (IVoucherOrderService) AopContext.currentProxy();

//        4.返回订单ID
        return Result.ok(orderId);
    }
//    @Override
//    public Result seckillVoucher(Long voucherId) {
//        Long userId = UserHolder.getUser().getId();
////        执行Lua脚本
//        Long result = stringRedisTemplate.execute(
//                SECKILL_SCRIPT,
//                Collections.emptyList(),
//                voucherId.toString(),userId.toString()
//        );
////        2.判断是否为0
//        int r = result.intValue();
//        if(r != 0) {
////        2.1不是0，代表没有购买资格
//            return Result.fail( r == 1?"库存 不足":"异常 下单");
//        }
////        2.2 为0，有购买资格，把下单信息保存到阻塞队列
//        VoucherOrder voucherOrder = new VoucherOrder();
////        2.3订单id
//        long orderId = redisIdWorker.nextId("order");
//        voucherOrder.setId(orderId);
////        2.4用户id
//        voucherOrder.setUserId(userId);
////        2.5代金券 id
//        voucherOrder.setVoucherId(voucherId);
////        2.6放回阻塞队列
//        orderTasks.add(voucherOrder);
//
////        3.获取代理对象
//        proxy = (IVoucherOrderService) AopContext.currentProxy();
//
////        4.返回订单ID
//        return Result.ok(orderId);
//    }
//    @Override
//
//    public Result seckillVoucher(Long voucherId) {
////        1.查询优惠券
//        SeckillVoucher voucher = SeckillVoucherService.getById(voucherId);
////        2.判断秒杀是否开始
//        if(voucher.getBeginTime().isAfter(LocalDateTime.now())){
//            return Result.fail("秒杀尚未开始");
//        }
////        3.判断秒杀是否结束
//        if(voucher.getEndTime().isBefore(LocalDateTime.now())){
//            return Result.fail("秒杀已结束");
//        }
//
////        4.判断库存是否充足
//        if(voucher.getStock() < 1){
//            return Result.fail("库存不足");
//        }
//
//        //        5.扣减库存
//        boolean success = iSeckillVoucherService.update()
//                .setSql("stock = stock -1") //set stock = stock -1
//                .eq("voucher_id", voucherId).gt("stock",0)//where stock > 0
//                .update();
//        if(!success){
//            return Result.fail("库存不足");
//        }
//
//        Long userId = UserHolder.getUser().getId();
//
////        创建锁对象
////        SimpleRedisLock lock = new SimpleRedisLock("order:" + userId, stringRedisTemplate);
//        RLock lock = redissonClient.getLock("lock:order:" + userId);
//
////          获取锁
//        boolean isLocked = lock.tryLock();
////        判断是否有获取成功
//        if(!isLocked){
////            获取锁失败
//            return Result.fail("不允许重复下单");
//        }
//        try {
/// /            获取事务有关的代理对象
//            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
//            return proxy.createVoucherOrder(voucherId);
//        } catch (IllegalStateException e) {
//            throw new RuntimeException(e);
//        } finally {
//            lock.unlock();
//        }
//    }


    @Transactional
    public void createVoucherOrder(VoucherOrder voucherOrder) {

//        6.一人 一单
        Long userId = voucherOrder.getUserId();


//        6.1 查询订单
        Long count= query().eq("user_id",userId).eq("voucher_id", voucherOrder.getVoucherId()).count();

//        6.2 判断是否已经下过单
        if (count > 0){
            log.error("不能重复下单");
        }
//        6.3扣减库存
        Boolean success = iSeckillVoucherService.update()
                .setSql("stock = stock -1")
                        .eq("voucher_id",voucherOrder.getVoucherId()).gt("stock",0)
                        .update();
        if(!success){
            log.error("库存不足");
            return;
        }

//        7.创建订单

        save(voucherOrder);

    }
}
