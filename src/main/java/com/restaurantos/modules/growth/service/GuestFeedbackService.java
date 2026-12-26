package com.restaurantos.modules.growth.service;
import com.restaurantos.modules.growth.dto.GuestFeedbackRequest;
import com.restaurantos.modules.growth.repository.GuestFeedbackDao;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.security.*;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
@Service
public class GuestFeedbackService{
 private final GuestFeedbackDao dao;
 public GuestFeedbackService(GuestFeedbackDao dao){this.dao=dao;}
 @Transactional public void submit(GuestFeedbackRequest r){
  if(r.token()==null||!r.token().matches("[a-f0-9]{64}")||r.rating()<1||r.rating()>5||r.comment()!=null&&r.comment().length()>2000)
   throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid feedback");
  String comment=r.comment()==null?"":r.comment().strip();
  if(!dao.submit(hash(r.token()),r.rating(),comment))throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Feedback invitation is invalid or expired");
 }
 private String hash(String token){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
}
