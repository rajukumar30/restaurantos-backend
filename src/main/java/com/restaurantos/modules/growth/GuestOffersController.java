package com.restaurantos.modules.growth;
import com.restaurantos.common.api.ApiResponse;
import com.restaurantos.common.web.ClientAddress;
import com.restaurantos.modules.growth.service.GuestOffersService;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import jakarta.servlet.http.HttpServletRequest;
import com.restaurantos.modules.orders.dto.OrderDto.OrderLineRequest;
import com.restaurantos.modules.growth.service.CouponCheckLimiter;
@RestController
public class GuestOffersController{
 private final GuestOffersService service;
 private final CouponCheckLimiter limiter;
 public GuestOffersController(GuestOffersService service,CouponCheckLimiter limiter){this.service=service;this.limiter=limiter;}
 public record OfferCheck(@NotBlank @Pattern(regexp="[A-Za-z0-9_-]{3,40}") String code,
     @Size(min=1,max=50) List<@NotNull @Valid OrderLineRequest> items){}
 @GetMapping("/api/v1/public/qr/{qr}/offers") public ApiResponse<List<Map<String,Object>>> list(@PathVariable String qr){return ApiResponse.success("Offers",service.list(qr));}
 @PostMapping("/api/v1/public/qr/{qr}/offers/check") public ApiResponse<Map<String,Object>> check(@PathVariable String qr,@Valid @RequestBody OfferCheck request,HttpServletRequest http){
  limiter.check(ClientAddress.of(http));
  return ApiResponse.success("Coupon found",service.check(qr,request.code(),request.items()));}
}
