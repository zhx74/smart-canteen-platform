package com.campus.canteen.service;

import com.campus.canteen.dto.*;
import com.campus.canteen.entity.Orders;
import com.campus.canteen.result.PageResult;
import com.campus.canteen.vo.OrderPaymentVO;
import com.campus.canteen.vo.OrderStatisticsVO;
import com.campus.canteen.vo.OrderSubmitVO;
import com.campus.canteen.vo.OrderVO;

public interface OrderService {

    // 用户下单
    OrderSubmitVO submitOrder(OrdersSubmitDTO ordersSubmitDTO);

    /**
     * 用户端订单分页查�?
     *
     * @param page
     * @param pageSize
     * @param status
     * @return
     */
    PageResult pageQuery4User(int page, int pageSize, Integer status);

    /**
     * 查询订单详情
     * @param id
     * @return
     */
    OrderVO details(Long id);

    /**
     * 用户取消订单
     * @param id
     */
    void userCancelById(Long id) throws Exception;

    /**
     * 再来一单
     *
     * @param id
     */
    void repetition(Long id);

    /**
     * 条件搜索订单
     * @param ordersPageQueryDTO
     * @return
     */
    PageResult conditionSearch(OrdersPageQueryDTO ordersPageQueryDTO);

    /**
     * 各个状态的订单数量统计
     * @return
     */
    OrderStatisticsVO statistics();

    /**
     * 接单
     *
     * @param ordersConfirmDTO
     */
    void confirm(OrdersConfirmDTO ordersConfirmDTO);

    /**
     * 拒单
     *
     * @param ordersRejectionDTO
     */
    void rejection(OrdersRejectionDTO ordersRejectionDTO) throws Exception;

    /**
     * 商家取消订单
     *
     * @param ordersCancelDTO
     */
    void cancel(OrdersCancelDTO ordersCancelDTO) throws Exception;

    /**
     * 派送订单
     *
     * @param id
     */
    void delivery(Long id);

    /**
     * 完成订单
     *
     * @param id
     */
    void complete(Long id);

    /**
     * 订单支付
     * @param ordersPaymentDTO
     * @return
     */
    OrderPaymentVO payment(OrdersPaymentDTO ordersPaymentDTO) throws Exception;

    /**
     * 支付成功，修改订单状态
     * @param outTradeNo
     */
    void paySuccess(String outTradeNo);

    // 客户催单
    void reminder(Long id);

    /**
     * 取消订单并归还库存（幂等）。用户取消、商家拒单、商家取消、超时自动取消
     * 所有入口统一走这里，重复调用只会生效一次，不会重复归还库存。
     *
     * @param orderId      订单id
     * @param cancelFields 取消时需要一并写入的字段（取消原因、拒单原因、退款状态等），可为 null
     * @return true 表示本次真正完成了取消，false 表示订单此前已被取消
     */
    boolean cancelOrderAndRestoreStock(Long orderId, Orders cancelFields);

    /**
     * 延时消息发送失败时的本地补偿入口：直接取消订单并归还库存。
     *
     * <p>延时消息的发送与下单事务无法原子。发送抛异常、或 broker 回 nack 时，订单已经落库、
     * 库存已经扣减，却没有消息来取消它 —— 订单会永久停在"待支付"、库存永久被占。
     * 这里把"跨系统不一致"收敛成"本地可确定的一致性"。
     *
     * <p>为什么可以无条件补偿也不会错：{@link #cancelOrderAndRestoreStock} 内部用
     * status in (1,2,3,4) 的条件更新做幂等。万一失败判断有误（消息其实已经进了 broker），
     * 那条延时消息稍后到达时消费者会查到状态已是"已取消"，直接返回，不会二次归还库存。
     *
     * @param orderId 订单id
     * @param reason  写入 cancel_reason 的取消原因
     */
    void compensateDelayMessageFailure(Long orderId, String reason);
}






