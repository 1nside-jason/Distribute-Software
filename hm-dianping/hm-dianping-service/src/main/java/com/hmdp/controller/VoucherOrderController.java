package com.hmdp.controller;


import com.alibaba.csp.sentinel.annotation.SentinelResource;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import com.hmdp.config.SeckillProperties;
import com.hmdp.dto.Result;
import com.hmdp.service.IVoucherOrderService;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.*;

/**
 * <p>
 *  前端控制器
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@RestController
@RequestMapping("/voucher-order")
public class VoucherOrderController {
    @Resource
    private IVoucherOrderService voucherOrderService;
    @Resource
    private SeckillProperties seckillProperties;

    @PostMapping("seckill/{id}")
    @SentinelResource(value = "seckillVoucher", blockHandler = "seckillBlockHandler")
    public Result seckillVoucher(@PathVariable("id") Long voucherId) {
        return voucherOrderService.seckillVoucher(voucherId);
    }

    // Sentinel 限流/熔断降级处理
    public Result seckillBlockHandler(@PathVariable("id") Long voucherId, BlockException ex) {
        return Result.fail("当前请求过多，请稍后再试");
    }

    // 动态配置测试接口：查看当前 Nacos 下发的属性值
    @GetMapping("/config")
    public Result getConfig() {
        return Result.ok("maxOrderPerUser=" + seckillProperties.getMaxOrderPerUser());
    }

    /**
     * 按订单ID查询订单（支持幂等性校验）
     */
    @GetMapping("/{orderId}")
    public Result queryOrderById(@PathVariable Long orderId) {
        return voucherOrderService.queryOrderById(orderId);
    }

    /**
     * 按用户ID查询该用户所有秒杀订单
     */
    @GetMapping("/user/{userId}")
    public Result queryOrdersByUserId(@PathVariable Long userId) {
        return voucherOrderService.queryOrdersByUserId(userId);
    }
}
