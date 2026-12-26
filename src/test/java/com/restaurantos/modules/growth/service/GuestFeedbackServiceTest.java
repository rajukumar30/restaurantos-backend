package com.restaurantos.modules.growth.service;
import com.restaurantos.modules.growth.dto.GuestFeedbackRequest;
import com.restaurantos.modules.growth.repository.GuestFeedbackDao;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
class GuestFeedbackServiceTest{
 private final GuestFeedbackDao dao=mock(GuestFeedbackDao.class);
 private final GuestFeedbackService service=new GuestFeedbackService(dao);
 @Test void rejectsInvalidTokensAndRatingsBeforeDatabase(){
  assertThrows(ResponseStatusException.class,()->service.submit(new GuestFeedbackRequest("invalid",5,"Good")));
  assertThrows(ResponseStatusException.class,()->service.submit(new GuestFeedbackRequest("a".repeat(64),6,"Good")));
  verifyNoInteractions(dao);
 }
 @Test void onlyValidReceiptCanSubmitAndTokenIsHashed(){
  String token="a".repeat(64);
  assertThrows(ResponseStatusException.class,()->service.submit(new GuestFeedbackRequest(token,5,"Good")));
  verify(dao).submit(argThat(hash->hash.length()==64&&!hash.equals(token)),eq(5),eq("Good"));
  when(dao.submit(anyString(),eq(5),eq("Good"))).thenReturn(true);
  assertDoesNotThrow(()->service.submit(new GuestFeedbackRequest(token,5,"Good")));
 }
}
